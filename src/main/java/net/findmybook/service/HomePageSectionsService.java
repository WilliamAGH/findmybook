package net.findmybook.service;

import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.LoadingCache;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import net.findmybook.dto.BookCard;
import net.findmybook.dto.BookDetail;
import net.findmybook.dto.RecommendationCard;
import net.findmybook.model.Book;
import net.findmybook.util.BookDomainMapper;
import net.findmybook.util.UuidUtils;
import org.springframework.util.StringUtils;
import net.findmybook.util.cover.CoverPrioritizer;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Coordinates homepage and book-detail section loading outside the HTTP layer.
 */
@Service
public class HomePageSectionsService {
    private static final Logger log = LoggerFactory.getLogger(HomePageSectionsService.class);

    /** Most ranked popular books any homepage request can use; request limits derive from it. */
    public static final int POPULAR_RANKING_CAPACITY = 72;

    /**
     * Oldest ranking a request may read. The warmup replaces rankings far more often, so an
     * entry this old means refreshes are failing and the next request recomputes it loudly.
     */
    private static final Duration POPULAR_RANKING_MAX_AGE = Duration.ofHours(1);

    private final LoadingCache<RecentBookViewRepository.ViewWindow, List<RecentBookViewRepository.BookViewAggregate>>
        popularRankings;

    private final RecentlyViewedService recentlyViewedService;
    private final RecentBookViewRepository recentBookViewRepository;
    private final NewYorkTimesService newYorkTimesService;
    private final BookSearchService bookSearchService;
    private final BookIdentifierResolver bookIdentifierResolver;
    private final BookDataOrchestrator bookDataOrchestrator;

    /**
     * Creates the homepage sections service.
     *
     * @param recentlyViewedService service that resolves recently viewed identifiers
     * @param recentBookViewRepository repository used for popularity aggregates
     * @param newYorkTimesService service that loads bestseller cards
     * @param bookSearchService service for repository-backed card/detail lookups
     * @param bookIdentifierResolver resolver for non-UUID book identifiers
     * @param bookDataOrchestrator orchestrator for canonical book hydration
     */
    public HomePageSectionsService(RecentlyViewedService recentlyViewedService,
                                   RecentBookViewRepository recentBookViewRepository,
                                   NewYorkTimesService newYorkTimesService,
                                   BookSearchService bookSearchService,
                                   BookIdentifierResolver bookIdentifierResolver,
                                   BookDataOrchestrator bookDataOrchestrator) {
        this.recentlyViewedService = recentlyViewedService;
        this.recentBookViewRepository = recentBookViewRepository;
        this.newYorkTimesService = newYorkTimesService;
        this.bookSearchService = bookSearchService;
        this.bookIdentifierResolver = bookIdentifierResolver;
        this.bookDataOrchestrator = bookDataOrchestrator;
        this.popularRankings = Caffeine.newBuilder()
            .expireAfterWrite(POPULAR_RANKING_MAX_AGE)
            .build(this::fetchPopularRanking);
    }

    /**
     * Loads the current bestseller shelf used on homepage surfaces.
     *
     * @param maxBestsellers maximum number of cards to emit
     * @return bestseller cards from the NYT source
     */
    public Mono<List<BookCard>> loadCurrentBestsellers(int maxBestsellers) {
        return newYorkTimesService.getCurrentBestSellersCards("hardcover-fiction", maxBestsellers)
            .map(cards -> cards.stream().limit(maxBestsellers).toList());
    }

    /**
     * Loads recently viewed books ranked by last-viewed timestamp.
     *
     * @param maxRecentBooks maximum number of cards to emit
     * @return ordered recent book cards
     */
    public Mono<List<BookCard>> loadRecentBooks(int maxRecentBooks) {
        return Mono.fromCallable(() -> {
            List<String> bookIds = recentlyViewedService.getRecentlyViewedBookIds(maxRecentBooks);
            if (bookIds.isEmpty()) {
                log.debug("No recently viewed books, returning empty list");
                return List.<BookCard>of();
            }
            return loadCardsByRankedIdentifiers(bookIds);
        })
            .subscribeOn(Schedulers.boundedElastic());
    }

    /**
     * Loads the most-viewed books for the requested rolling window.
     *
     * @param viewWindow aggregate window selector
     * @param maxPopularBooks upper bound for returned cards
     * @return ranked popular-book cards for homepage rendering
     */
    public Mono<List<BookCard>> loadPopularBooks(RecentBookViewRepository.ViewWindow viewWindow, int maxPopularBooks) {
        return Mono.fromCallable(() -> {
            if (viewWindow == null || maxPopularBooks <= 0) {
                return List.<BookCard>of();
            }
            if (!recentBookViewRepository.isEnabled()) {
                log.debug("Recent book view repository disabled; returning empty popular books");
                return List.<BookCard>of();
            }
            List<String> rankedBookIds = popularRankings.get(viewWindow).stream()
                .map(RecentBookViewRepository.BookViewAggregate::bookId)
                .filter(StringUtils::hasText)
                .distinct()
                .limit(maxPopularBooks)
                .toList();
            if (rankedBookIds.isEmpty()) {
                return List.<BookCard>of();
            }
            return loadCardsByRankedIdentifiers(rankedBookIds);
        })
            .subscribeOn(Schedulers.boundedElastic());
    }

    /**
     * Recomputes the popular-book ranking for every view window.
     *
     * <p>Each ranking aggregates every view event in its window, which takes hundreds of
     * milliseconds warm and several seconds cold, so the scheduled warmup runs it instead
     * of homepage requests. Each window refreshes independently; a failed window keeps its
     * previous ranking until it expires, and the failures are rethrown once every window
     * has been attempted.</p>
     */
    public void refreshPopularRankings() {
        if (!recentBookViewRepository.isEnabled()) {
            return;
        }
        IllegalStateException refreshFailure = null;
        for (RecentBookViewRepository.ViewWindow viewWindow : RecentBookViewRepository.ViewWindow.values()) {
            try {
                popularRankings.put(viewWindow, fetchPopularRanking(viewWindow));
            } catch (IllegalStateException windowFailure) {
                if (refreshFailure == null) {
                    refreshFailure = new IllegalStateException("Popular ranking refresh failed", windowFailure);
                } else {
                    refreshFailure.addSuppressed(windowFailure);
                }
            }
        }
        if (refreshFailure != null) {
            throw refreshFailure;
        }
    }

    private List<RecentBookViewRepository.BookViewAggregate> fetchPopularRanking(
        RecentBookViewRepository.ViewWindow viewWindow) {
        return recentBookViewRepository.fetchMostViewedBooks(viewWindow, POPULAR_RANKING_CAPACITY);
    }

    private List<BookCard> loadCardsByRankedIdentifiers(List<String> rankedBookIds) {
        List<UUID> uuids = rankedBookIds.stream()
            .map(this::resolveToUuid)
            .filter(Objects::nonNull)
            .distinct()
            .toList();

        if (uuids.isEmpty()) {
            return List.of();
        }

        List<BookCard> cards = bookSearchService.fetchBookCards(uuids);
        if (cards.isEmpty()) {
            return List.of();
        }

        Map<String, Integer> originalOrder = new LinkedHashMap<>();
        for (int index = 0; index < uuids.size(); index++) {
            originalOrder.putIfAbsent(uuids.get(index).toString(), index);
        }

        List<BookCard> ordered = new ArrayList<>(cards);
        ordered.sort(Comparator.comparingInt(card -> originalOrder.getOrDefault(card.id(), Integer.MAX_VALUE)));
        return ordered;
    }

    private UUID resolveToUuid(String identifier) {
        UUID direct = UuidUtils.parseUuidOrNull(identifier);
        if (direct != null) {
            return direct;
        }
        return bookIdentifierResolver.resolveToUuid(identifier).orElseGet(() -> {
            log.warn("Unable to resolve ranked book identifier '{}' to UUID", identifier);
            return null;
        });
    }

    /**
     * Loads top category facets for the categories SPA route.
     *
     * @param limit maximum number of facets to return
     * @param minBooks minimum number of books required for inclusion
     * @return ordered category facet list
     */
    public List<BookSearchService.CategoryFacet> loadCategoryFacets(int limit, int minBooks) {
        return bookSearchService.fetchCategoryFacets(limit, minBooks);
    }

    /**
     * Loads similar books for a single identifier.
     *
     * @param bookIdentifier identifier that resolves to a canonical UUID
     * @param recommendationLimit recommendation candidate count requested from search
     * @param maxReturnedBooks maximum number of mapped books to return
     * @return ordered similar books with cover prioritization applied
     */
    public Mono<List<Book>> loadSimilarBooks(String bookIdentifier, int recommendationLimit, int maxReturnedBooks) {
        return Mono.fromCallable(() -> bookIdentifierResolver.resolveToUuid(bookIdentifier))
            .subscribeOn(Schedulers.boundedElastic())
            .flatMap(optionalUuid -> optionalUuid
                .map(uuid -> fetchAndMapSimilarBooks(uuid, recommendationLimit, maxReturnedBooks))
                .orElseGet(() -> Mono.just(List.<Book>of())))
            .timeout(Duration.ofMillis(1500));
    }

    private Mono<List<Book>> fetchAndMapSimilarBooks(UUID bookUuid, int recommendationLimit, int maxReturnedBooks) {
        return Mono.fromCallable(() -> {
            List<RecommendationCard> cards = bookSearchService.fetchRecommendationCards(bookUuid, recommendationLimit);
            if (cards == null || cards.isEmpty()) {
                return List.<Book>of();
            }
            List<Book> mapped = mapCardsToBooks(cards, maxReturnedBooks);
            if (!mapped.isEmpty()) {
                applyCoverPrioritization(mapped);
            }
            return mapped;
        }).subscribeOn(Schedulers.boundedElastic());
    }

    private List<Book> mapCardsToBooks(List<RecommendationCard> cards, int maxReturnedBooks) {
        return cards.stream()
            .filter(card -> card != null && card.card() != null)
            .map(card -> BookDomainMapper.fromCard(card.card()))
            .filter(Objects::nonNull)
            .limit(maxReturnedBooks)
            .toList();
    }

    private void applyCoverPrioritization(List<Book> books) {
        Map<String, Integer> insertionOrder = new LinkedHashMap<>();
        for (int index = 0; index < books.size(); index++) {
            Book candidate = books.get(index);
            if (candidate != null && StringUtils.hasText(candidate.getId())) {
                insertionOrder.putIfAbsent(candidate.getId(), index);
            }
        }
        books.sort(CoverPrioritizer.bookComparator(insertionOrder));
    }

    /**
     * Locates a canonical book for slug, UUID, or alternate identifier inputs.
     *
     * @param identifier incoming public route identifier
     * @return resolved canonical book when available
     */
    public Mono<Book> locateBook(String identifier) {
        if (!StringUtils.hasText(identifier)) {
            return Mono.empty();
        }
        String trimmed = identifier.trim();
        return Mono.fromCallable(() -> findBook(trimmed))
            .subscribeOn(Schedulers.boundedElastic())
            .flatMap(opt -> opt.map(Mono::just).orElseGet(Mono::empty));
    }

    /**
     * Records a recently viewed book in persistence and local cache flows.
     *
     * @param book canonical book to record
     */
    public void recordRecentlyViewed(Book book) {
        if (book == null) {
            throw new IllegalArgumentException("Cannot record recently viewed state for null book");
        }
        recentlyViewedService.addToRecentlyViewed(book);
    }

    private Optional<Book> findBook(String identifier) {
        Optional<Book> canonicalBySlug = bookDataOrchestrator.getBookFromDatabaseBySlug(identifier);
        if (canonicalBySlug.isPresent()) {
            return canonicalBySlug;
        }

        Optional<Book> canonicalById = bookDataOrchestrator.getBookFromDatabase(identifier);
        if (canonicalById.isPresent()) {
            return canonicalById;
        }

        Optional<BookDetail> bySlug = bookSearchService.fetchBookDetailBySlug(identifier);
        if (bySlug.isPresent()) {
            return Optional.of(BookDomainMapper.fromDetail(bySlug.get()));
        }

        Optional<UUID> maybeUuid = bookIdentifierResolver.resolveToUuid(identifier);
        if (maybeUuid.isEmpty()) {
            return Optional.empty();
        }
        UUID uuid = maybeUuid.get();

        Optional<BookDetail> detail = bookSearchService.fetchBookDetail(uuid);
        if (detail.isPresent()) {
            return Optional.of(BookDomainMapper.fromDetail(detail.get()));
        }

        return bookSearchService.fetchBookCard(uuid)
            .map(BookDomainMapper::fromCard);
    }
}
