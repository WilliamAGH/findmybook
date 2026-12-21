package net.findmybook.service;

import net.findmybook.mapper.GoogleBooksMapper;
import net.findmybook.model.Book;
import net.findmybook.model.image.CoverImageSource;
import net.findmybook.model.image.ImageResolutionPreference;
import net.findmybook.repository.BookQueryRepository;
import net.findmybook.support.search.GoogleExternalSearchFlow;
import net.findmybook.support.search.PostgresSearchResultHydrator;
import net.findmybook.support.search.CandidateKeyResolver;
import net.findmybook.support.search.SearchCandidatePersistence;
import net.findmybook.support.search.SearchPageAssembler;
import net.findmybook.support.search.SearchQuerySnapshotStore;
import net.findmybook.util.ApplicationConstants;
import net.findmybook.util.PagingUtils;
import net.findmybook.util.SearchExternalProviderUtils;
import net.findmybook.util.SearchQueryUtils;
import net.findmybook.util.cover.CoverQuality;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Coordinates paginated search using repository-backed DTO projections.
 * Executes postgres-first search with deterministic ordering and deduplication.
 */
@Service
public class SearchPaginationService {
    private static final Logger log = LoggerFactory.getLogger(SearchPaginationService.class);

    static final int SEARCH_SNAPSHOT_WINDOW_CAP = ApplicationConstants.Paging.MAX_TIERED_LIMIT;
    static final int GOOGLE_SNAPSHOT_SUPPLEMENT_CAP =
        ApplicationConstants.ExternalServices.GOOGLE_BOOKS_MAX_RESULTS_PER_REQUEST;
    private final BookSearchService bookSearchService;
    private final PostgresSearchResultHydrator postgresSearchResultHydrator;
    private final SearchPageAssembler searchPageAssembler;
    private final SearchQuerySnapshotStore searchQuerySnapshotStore;
    private final Optional<OpenLibraryBookDataService> openLibraryBookDataService;
    private final GoogleExternalSearchFlow googleExternalSearchFlow;
    private final SearchCandidatePersistence searchCandidatePersistence;
    private final SearchRealtimeCoordinator searchRealtimeCoordinator;

    SearchPaginationService(BookSearchService bookSearchService,
                            BookQueryRepository bookQueryRepository,
                            Optional<GoogleApiFetcher> googleApiFetcher,
                            Optional<GoogleBooksMapper> googleBooksMapper) {
        this(
            bookSearchService,
            bookQueryRepository,
            googleApiFetcher,
            googleBooksMapper,
            Optional.empty(),
            Optional.empty(),
            Optional.empty(),
            true
        );
    }

    @Autowired
    public SearchPaginationService(BookSearchService bookSearchService,
                                   BookQueryRepository bookQueryRepository,
                                   Optional<GoogleApiFetcher> googleApiFetcher,
                                   Optional<GoogleBooksMapper> googleBooksMapper,
                                   Optional<OpenLibraryBookDataService> openLibraryBookDataService,
                                   Optional<BookDataOrchestrator> bookDataOrchestrator,
                                   Optional<ApplicationEventPublisher> eventPublisher,
                                   @Value("${app.features.persist-search-results:true}") boolean persistSearchResultsEnabled) {
        this.bookSearchService = Objects.requireNonNull(bookSearchService, "bookSearchService");
        this.postgresSearchResultHydrator = new PostgresSearchResultHydrator(bookQueryRepository);
        this.searchPageAssembler = new SearchPageAssembler();
        this.searchQuerySnapshotStore = new SearchQuerySnapshotStore();
        this.openLibraryBookDataService = openLibraryBookDataService != null ? openLibraryBookDataService : Optional.empty();
        this.googleExternalSearchFlow = new GoogleExternalSearchFlow(googleApiFetcher, googleBooksMapper);
        this.searchCandidatePersistence = new SearchCandidatePersistence(bookDataOrchestrator, persistSearchResultsEnabled);
        this.searchRealtimeCoordinator = new SearchRealtimeCoordinator(eventPublisher);
    }

    /**
     * Executes a postgres-first paginated search and optionally supplements the requested
     * result window with external providers.
     *
     * @param request normalized search request
     * @return page payload containing ordered items and pagination metadata
     */
    public Mono<SearchPage> search(SearchRequest request) {
        PagingUtils.Window requestedWindow = PagingUtils.window(
            request.startIndex(),
            request.maxResults(),
            ApplicationConstants.Paging.DEFAULT_SEARCH_LIMIT,
            ApplicationConstants.Paging.MIN_SEARCH_LIMIT,
            ApplicationConstants.Paging.MAX_SEARCH_LIMIT,
            0
        );
        long startNanos = System.nanoTime();
        SearchRequest snapshotRequest = request.atStartIndex(0);

        return searchQuerySnapshotStore.getOrLoad(snapshotRequest, canonicalRequest -> {
            PagingUtils.Window snapshotWindow = new PagingUtils.Window(
                0,
                requestedWindow.limit(),
                SEARCH_SNAPSHOT_WINDOW_CAP
            );
            return performSearch(canonicalRequest, snapshotWindow)
                .doOnNext(snapshot -> searchRealtimeCoordinator.trigger(canonicalRequest, snapshot));
        })
            .map(snapshot -> searchPageAssembler.slicePage(snapshot, requestedWindow))
            .doOnNext(this::persistVisibleExternalCandidates)
            .doOnNext(page -> logPageMetrics(request, requestedWindow, page, startNanos));
    }

    private Mono<SearchPage> performSearch(SearchRequest request,
                                           PagingUtils.Window window) {
        return Mono.fromCallable(() -> bookSearchService.searchBooks(request.query(), window.totalRequested()))
            .subscribeOn(Schedulers.boundedElastic())
            .map(results -> postgresSearchResultHydrator.filterByPublishedYear(results, request.publishedYear()))
            .map(postgresSearchResultHydrator::mapOrderedResults)
            .map(list -> searchPageAssembler.buildPage(
                request.query(),
                request.orderBy(),
                request.coverSource(),
                request.resolutionPreference(),
                request.publishedYear(),
                list,
                window
            ))
            .flatMap(page -> maybeFallback(request, window, page));
    }

    /**
     * Attempts to backfill empty search results using external providers while respecting runtime
     * feature flags and rate-limit guards. Open Library is the primary external provider and
     * Google Books supplements remaining slots when Open Library does not satisfy the request.
     */
    private Mono<SearchPage> maybeFallback(SearchRequest request,
                                           PagingUtils.Window window,
                                           SearchPage currentPage) {
        boolean openLibraryAvailable = openLibraryBookDataService.isPresent();
        boolean googleAvailable = googleExternalSearchFlow.isAvailable();
        int requestedWindow = requestedExternalWindow(window);
        boolean canUseExternalProviders = (openLibraryAvailable || googleAvailable)
            && !SearchQueryUtils.isWildcard(request.query())
            && requestedWindow > 0;

        if (!canUseExternalProviders) {
            return Mono.just(currentPage);
        }

        boolean shouldSupplementSnapshot = (currentPage.totalUnique() < requestedWindow
            || "relevance".equals(request.orderBy()))
            && !hasResolvedQuery(request, currentPage.uniqueResults());
        if (!shouldSupplementSnapshot) {
            return Mono.just(currentPage);
        }

        // Always hydrate from offset 0 to keep merged sorting/slicing deterministic for later pages.
        return streamOpenLibraryCandidates(request, 0, requestedWindow)
            .onErrorResume(
                ex -> !SearchExternalProviderUtils.isLocalAdmissionDenied(ex),
                ex -> {
                    log.warn(
                        "Open Library search fallback unavailable for query '{}'; continuing with catalog and secondary providers: {}",
                        request.query(),
                        ex.getMessage()
                    );
                    return Flux.empty();
                }
            )
            .collectList()
            .flatMap(primaryCandidates -> {
                int googleSupplementLimit = googleSupplementLimit(
                    request,
                    requestedWindow,
                    currentPage.uniqueResults(),
                    primaryCandidates,
                    googleAvailable
                );
                if (googleSupplementLimit <= 0) {
                    return Mono.just(mergeFallbackResults(primaryCandidates, currentPage, window, request));
                }

                return googleExternalSearchFlow
                    .streamCandidates(request.query(), request.orderBy(), request.publishedYear(), googleSupplementLimit)
                    .collectList()
                    .map(secondaryCandidates -> {
                        List<Book> combined = new ArrayList<>(primaryCandidates.size() + secondaryCandidates.size());
                        combined.addAll(primaryCandidates);
                        combined.addAll(secondaryCandidates);
                        return mergeFallbackResults(combined, currentPage, window, request);
                    })
                    .onErrorResume(
                        ex -> !SearchExternalProviderUtils.isLocalAdmissionDenied(ex),
                        ex -> {
                            log.warn(
                                "Google Books search supplement failed for query '{}'; returning catalog and primary fallback results: {}",
                                request.query(),
                                ex.getMessage()
                            );
                            return Mono.just(mergeFallbackResults(primaryCandidates, currentPage, window, request));
                        }
                    );
            });
    }

    private int requestedExternalWindow(PagingUtils.Window window) {
        int minimumWindow = Math.max(1, window.limit());
        int desiredWindow = Math.max(minimumWindow, window.totalRequested());
        return Math.min(desiredWindow, SEARCH_SNAPSHOT_WINDOW_CAP);
    }

    private boolean hasResolvedQuery(SearchRequest request, List<Book> candidates) {
        return "relevance".equals(request.orderBy()) && searchPageAssembler.hasDirectMatch(
            candidates, request.query(), request.coverSource(), request.resolutionPreference());
    }

    private int googleSupplementLimit(SearchRequest request, int requestedWindow,
                                      List<Book> existingResults,
                                      List<Book> openLibraryCandidates,
                                       boolean googleAvailable) {
        if (!googleAvailable || hasResolvedQuery(request, openLibraryCandidates)) {
            return 0;
        }
        if (openLibraryBookDataService.isEmpty()) {
            return Math.min(requestedWindow, GOOGLE_SNAPSHOT_SUPPLEMENT_CAP);
        }
        int projectedUnique = projectedUniqueCount(existingResults, openLibraryCandidates);
        int missingCandidates = "relevance".equals(request.orderBy())
            ? requestedWindow : Math.max(0, requestedWindow - projectedUnique);
        return Math.min(missingCandidates, GOOGLE_SNAPSHOT_SUPPLEMENT_CAP);
    }

    private int projectedUniqueCount(List<Book> existingResults, List<Book> fallbackCandidates) {
        List<Book> projectedBooks = new ArrayList<>();
        int uniqueCount = 0;
        if (existingResults != null) {
            for (Book existing : existingResults) {
                if (registerCandidateIdentity(projectedBooks, existing)) {
                    uniqueCount++;
                }
            }
        }
        if (fallbackCandidates != null) {
            for (Book candidate : fallbackCandidates) {
                if (registerCandidateIdentity(projectedBooks, candidate)) {
                    uniqueCount++;
                }
            }
        }
        return uniqueCount;
    }

    private Flux<Book> streamOpenLibraryCandidates(SearchRequest request, int startIndex, int maxResults) {
        if (openLibraryBookDataService.isEmpty()) {
            return Flux.empty();
        }
        String query = SearchExternalProviderUtils.normalizeExternalQuery(request.query());
        if (!StringUtils.hasText(query) || SearchQueryUtils.isWildcard(query) || maxResults <= 0) {
            return Flux.empty();
        }

        OpenLibraryBookDataService service = openLibraryBookDataService.get();
        List<Book> seenCandidates = new ArrayList<>();
        return service.queryBooksByEverything(query, request.orderBy(), startIndex, maxResults)
            .filter(Objects::nonNull)
            .map(SearchExternalProviderUtils::tagOpenLibraryFallback)
            .filter(book -> SearchExternalProviderUtils.matchesPublishedYear(book, request.publishedYear()))
            .filter(book -> registerCandidateIdentity(seenCandidates, book))
            .take(maxResults);
    }

    private SearchPage mergeFallbackResults(List<Book> fallbackBooks,
                                            SearchPage currentPage,
                                            PagingUtils.Window window,
                                            SearchRequest request) {
        List<Book> deduplicatedCandidates = deduplicateCandidates(fallbackBooks);
        if (deduplicatedCandidates.isEmpty()) {
            return currentPage;
        }

        List<Book> metadataRefreshCandidates = filterMetadataRefreshCandidates(deduplicatedCandidates, currentPage.uniqueResults());
        if (!metadataRefreshCandidates.isEmpty()) {
            searchCandidatePersistence.persist(metadataRefreshCandidates, "SEARCH_METADATA_REFRESH");
        }

        List<Book> mergedCandidates = new ArrayList<>(currentPage.uniqueResults().size() + deduplicatedCandidates.size());
        mergedCandidates.addAll(currentPage.uniqueResults());
        mergedCandidates.addAll(deduplicatedCandidates);

        return searchPageAssembler.buildPage(
            request.query(),
            request.orderBy(),
            request.coverSource(),
            request.resolutionPreference(),
            request.publishedYear(),
            mergedCandidates,
            window
        );
    }

    private List<Book> deduplicateCandidates(List<Book> fallbackBooks) {
        if (fallbackBooks == null || fallbackBooks.isEmpty()) {
            return List.of();
        }
        Map<String, Book> uniqueCandidates = new LinkedHashMap<>();
        for (Book candidate : fallbackBooks) {
            if (candidate == null) {
                continue;
            }
            Optional<String> candidateKey = CandidateKeyResolver.resolve(candidate);
            if (candidateKey.isEmpty() || CandidateKeyResolver.overlapsAny(uniqueCandidates.values(), candidate)) {
                continue;
            }
            uniqueCandidates.put(candidateKey.get(), candidate);
        }
        return List.copyOf(uniqueCandidates.values());
    }

    private boolean registerCandidateIdentity(List<Book> seenCandidates, Book candidate) {
        Optional<String> candidateKey = CandidateKeyResolver.resolve(candidate);
        if (candidateKey.isEmpty() || CandidateKeyResolver.overlapsAny(seenCandidates, candidate)) {
            return false;
        }
        seenCandidates.add(candidate);
        return true;
    }

    private void persistVisibleExternalCandidates(SearchPage page) {
        List<Book> externalPageItems = page.pageItems().stream()
            .filter(SearchExternalProviderUtils::isExternalFallback)
            .toList();
        searchCandidatePersistence.persist(externalPageItems, "SEARCH");
    }

    private List<Book> filterMetadataRefreshCandidates(List<Book> candidates, List<Book> existingResults) {
        if (candidates == null || candidates.isEmpty() || existingResults == null || existingResults.isEmpty()) {
            return List.of();
        }

        Map<String, Book> existingByFingerprint = new LinkedHashMap<>();
        for (Book existing : existingResults) {
            String fingerprint = contentFingerprint(existing);
            if (StringUtils.hasText(fingerprint)) {
                existingByFingerprint.putIfAbsent(fingerprint, existing);
            }
        }

        if (existingByFingerprint.isEmpty()) {
            return List.of();
        }

        List<Book> refreshCandidates = new ArrayList<>();
        for (Book candidate : candidates) {
            String fingerprint = contentFingerprint(candidate);
            if (!StringUtils.hasText(fingerprint)) {
                continue;
            }
            Book existing = existingByFingerprint.get(fingerprint);
            if (existing == null) {
                continue;
            }
            if (candidateImprovesMetadata(candidate, existing)) {
                refreshCandidates.add(candidate);
            }
        }
        return List.copyOf(refreshCandidates);
    }

    private boolean candidateImprovesMetadata(Book candidate, Book existing) {
        if (candidate == null || existing == null) {
            return false;
        }

        boolean improvesDescription = StringUtils.hasText(candidate.getDescription())
            && (!StringUtils.hasText(existing.getDescription())
            || candidate.getDescription().length() > existing.getDescription().length());

        boolean improvesPageCount = candidate.getPageCount() != null
            && candidate.getPageCount() > 0
            && (existing.getPageCount() == null || existing.getPageCount() <= 0);

        boolean improvesPublisher = StringUtils.hasText(candidate.getPublisher())
            && !StringUtils.hasText(existing.getPublisher());

        boolean improvesLanguage = StringUtils.hasText(candidate.getLanguage())
            && !StringUtils.hasText(existing.getLanguage());

        boolean improvesCover = hasRenderableCover(candidate) && !hasRenderableCover(existing);

        return improvesDescription || improvesPageCount || improvesPublisher || improvesLanguage || improvesCover;
    }

    private String contentFingerprint(Book book) {
        if (book == null) {
            return null;
        }
        String normalizedTitle = normalizeForFingerprint(book.getTitle());
        if (!StringUtils.hasText(normalizedTitle)) {
            return null;
        }
        String firstAuthor = (book.getAuthors() == null || book.getAuthors().isEmpty())
            ? ""
            : normalizeForFingerprint(book.getAuthors().getFirst());
        return normalizedTitle + "|" + firstAuthor;
    }

    private String normalizeForFingerprint(String value) {
        if (!StringUtils.hasText(value)) {
            return "";
        }
        return value.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "");
    }

    private boolean hasRenderableCover(Book book) {
        if (book == null) {
            return false;
        }
        return CoverQuality.rank(
            book.getS3ImagePath(),
            book.getExternalImageUrl(),
            book.getCoverImageWidth(),
            book.getCoverImageHeight(),
            book.getIsCoverHighResolution()
        ) > 0;
    }

    private void logPageMetrics(SearchRequest request,
                                PagingUtils.Window window,
                                SearchPage page,
                                long startNanos) {
        long elapsedMillis = Duration.ofNanos(System.nanoTime() - startNanos).toMillis();
        log.info(
            "Paginated search '{}' start={} size={} fetched={} hasMore={} prefetched={} ({} ms)",
            request.query(),
            window.startIndex(),
            window.limit(),
            page.totalUnique(),
            page.hasMore(),
            page.prefetchedCount(),
            elapsedMillis
        );
    }

    /**
     * Immutable request contract for paginated search.
     *
     * @param query normalized search text (non-null)
     * @param startIndex zero-based absolute offset into the result window (not a one-based page number)
     * @param maxResults requested page size for this response window
     * @param orderBy normalized sort key used by internal/external providers
     * @param coverSource preferred cover source filter
     * @param resolutionPreference preferred cover resolution filter
     * @param publishedYear optional publication-year filter
     */
    public record SearchRequest(String query,
                                int startIndex,
                                int maxResults,
                                String orderBy,
                                CoverImageSource coverSource,
                                ImageResolutionPreference resolutionPreference,
                                Integer publishedYear) {
        public SearchRequest(String query,
                             int startIndex,
                             int maxResults,
                             String orderBy,
                             CoverImageSource coverSource,
                             ImageResolutionPreference resolutionPreference) {
            this(query, startIndex, maxResults, orderBy, coverSource, resolutionPreference, null);
        }

        public SearchRequest {
            Objects.requireNonNull(query, "query");
            orderBy = SearchExternalProviderUtils.normalizeOrderBy(orderBy);
            coverSource = Optional.ofNullable(coverSource).orElse(CoverImageSource.ANY);
            resolutionPreference = Optional.ofNullable(resolutionPreference).orElse(ImageResolutionPreference.ANY);
            publishedYear = publishedYear != null && publishedYear > 0 ? publishedYear : null;
        }

        /**
         * Returns the same canonical search request at a different absolute offset.
         *
         * @param requestedStartIndex zero-based absolute offset
         * @return request preserving every search filter with the requested offset
         */
        public SearchRequest atStartIndex(int requestedStartIndex) {
            return new SearchRequest(
                query,
                requestedStartIndex,
                maxResults,
                orderBy,
                coverSource,
                resolutionPreference,
                publishedYear
            );
        }
    }

    /**
     * Immutable paginated response payload for search endpoints.
     *
     * @param query normalized search text
     * @param startIndex zero-based absolute offset echoed from the request
     * @param maxResults effective page size used for this response
     * @param totalRequested internal fetch window size (includes prefetch room)
     * @param totalUnique total unique candidates after filtering/deduplication
     * @param pageItems current page slice (derived from startIndex/maxResults)
     * @param uniqueResults full unique candidate window used to produce pageItems
     * @param hasMore whether another page exists after this slice
     * @param nextStartIndex next zero-based absolute offset when hasMore is true
     * @param prefetchedCount number of extra candidates already fetched beyond pageItems
     * @param orderBy normalized ordering key applied by the assembler
     * @param coverSource effective cover source filter applied by the assembler
     * @param resolutionPreference effective resolution preference applied by the assembler
     * @param publishedYear optional publication-year filter applied to the page
     */
    public record SearchPage(String query,
                             int startIndex,
                             int maxResults,
                             int totalRequested,
                             int totalUnique,
                             List<Book> pageItems,
                             List<Book> uniqueResults,
                             boolean hasMore,
                             int nextStartIndex,
                             int prefetchedCount,
                             String orderBy,
                             CoverImageSource coverSource,
                             ImageResolutionPreference resolutionPreference,
                             Integer publishedYear) {
        public SearchPage {
            pageItems = List.copyOf(Objects.requireNonNull(pageItems, "pageItems"));
            uniqueResults = List.copyOf(Objects.requireNonNull(uniqueResults, "uniqueResults"));
        }

        public SearchPage(String query,
                          int startIndex,
                          int maxResults,
                          int totalRequested,
                          int totalUnique,
                          List<Book> pageItems,
                          List<Book> uniqueResults,
                          boolean hasMore,
                          int nextStartIndex,
                          int prefetchedCount,
                          String orderBy,
                          CoverImageSource coverSource,
                          ImageResolutionPreference resolutionPreference) {
            this(
                query,
                startIndex,
                maxResults,
                totalRequested,
                totalUnique,
                pageItems,
                uniqueResults,
                hasMore,
                nextStartIndex,
                prefetchedCount,
                orderBy,
                coverSource,
                resolutionPreference,
                null
            );
        }
    }
}
