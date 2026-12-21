package net.findmybook.service;

import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.ratelimiter.RequestNotPermitted;
import net.findmybook.dto.BookAggregate;
import net.findmybook.model.Book;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;

import java.net.ConnectException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class SearchPaginationServiceFallbackTest extends AbstractSearchPaginationServiceTest {

    @Test
    void should_ResolveTitleAndAuthorSearchesWithoutSecondaryWork_When_PrimaryMatchesDirectly() {
        when(googleApiFetcher.isApiKeyAvailable()).thenReturn(true);
        for (String query : List.of("snow crash", "snow crash neal stephenson")) {
            when(bookSearchService.searchBooks(query, SearchPaginationService.SEARCH_SNAPSHOT_WINDOW_CAP))
                .thenReturn(List.of());
            Book book = buildOpenLibraryCandidate("OL38501W", "Snow Crash");
            book.setAuthors(List.of("Neal Stephenson"));
            when(openLibraryBookDataService.queryBooksByEverything(
                eq(query), eq("relevance"), eq(0), eq(SearchPaginationService.SEARCH_SNAPSHOT_WINDOW_CAP)))
                .thenReturn(Flux.just(book));
        }
        SearchPaginationService searchService = fallbackEnabledService();
        for (String query : List.of("snow crash", "snow crash neal stephenson")) {
            SearchPaginationService.SearchPage page = searchService.search(searchRequest(query, 0, 12, "relevance")).block();
            SearchPaginationService.SearchPage warmPage = searchService.search(searchRequest(query, 0, 12, "relevance")).block();
            assertThat(page).isNotNull();
            assertThat(page.pageItems()).extracting(Book::getTitle).containsExactly("Snow Crash");
            assertThat(warmPage).isEqualTo(page);
        }
        verify(googleApiFetcher, never()).streamSearchItems(anyString(), anyInt(), anyString(), any(), anyBoolean());
    }

    @Test
    @DisplayName("search() triggers Google API fallback when Postgres returns no matches")
    void searchInvokesFallbackWhenPostgresEmpty() {
        UUID fallbackId = UUID.randomUUID();

        when(bookSearchService.searchBooks("fallback", SearchPaginationService.SEARCH_SNAPSHOT_WINDOW_CAP))
            .thenReturn(List.of());
        when(googleApiFetcher.isApiKeyAvailable()).thenReturn(true);
        when(googleApiFetcher.isGoogleFallbackEnabled()).thenReturn(true);
        when(googleApiFetcher.streamSearchItems(
            "fallback", SearchPaginationService.GOOGLE_SNAPSHOT_SUPPLEMENT_CAP, "newest", null, true))
            .thenReturn(Flux.just(googleVolumeNode("google-vol-1", "Fallback Title")));

        BookAggregate aggregate = BookAggregate.builder()
            .title("Fallback Title")
            .authors(List.of("Google Author"))
            .identifiers(BookAggregate.ExternalIdentifiers.builder()
                .source("GOOGLE_BOOKS")
                .externalId(fallbackId.toString())
                .imageLinks(Map.of("thumbnail", "https://example.test/fallback.jpg"))
                .build())
            .build();
        when(googleBooksMapper.map(argThat(node -> "google-vol-1".equals(node.path("id").asString(""))))).thenReturn(aggregate);

        SearchPaginationService fallbackService = new SearchPaginationService(
            bookSearchService,
            bookQueryRepository,
            java.util.Optional.of(googleApiFetcher),
            java.util.Optional.of(googleBooksMapper)
        );

        SearchPaginationService.SearchPage page = fallbackService.search(searchRequest("fallback", 0, 12, "newest")).block();

        assertThat(page).isNotNull();
        assertThat(page.totalUnique()).isEqualTo(1);
        assertThat(page.pageItems()).extracting(Book::getId).containsExactly(fallbackId.toString());
        verify(googleApiFetcher, times(1)).streamSearchItems(
            "fallback", SearchPaginationService.GOOGLE_SNAPSHOT_SUPPLEMENT_CAP, "newest", null, true);
    }

    @Test
    @DisplayName("search() should use Open Library as primary fallback when Postgres returns no matches")
    void should_UseOpenLibraryPrimaryFallback_When_PostgresReturnsNoMatches() {
        List<Book> openLibraryCandidates = IntStream.range(0, 30)
            .mapToObj(index -> buildOpenLibraryCandidate("OL-PRIMARY-" + index, "Open Primary " + index))
            .toList();

        when(bookSearchService.searchBooks("fallback", SearchPaginationService.SEARCH_SNAPSHOT_WINDOW_CAP))
            .thenReturn(List.of());
        when(googleApiFetcher.isGoogleFallbackEnabled()).thenReturn(false);
        when(openLibraryBookDataService.queryBooksByEverything(
            eq("fallback"), anyString(), eq(0), eq(SearchPaginationService.SEARCH_SNAPSHOT_WINDOW_CAP)))
            .thenReturn(Flux.fromIterable(openLibraryCandidates));

        SearchPaginationService openLibraryPrimaryService = fallbackEnabledService();
        SearchPaginationService.SearchPage page = openLibraryPrimaryService.search(searchRequest("fallback", 0, 100, "newest")).block();

        assertThat(page).isNotNull();
        assertThat(page.totalUnique()).isEqualTo(30);
        assertThat(page.pageItems()).hasSize(30);
        verify(openLibraryBookDataService).queryBooksByEverything(
            "fallback",
            "newest",
            0,
            SearchPaginationService.SEARCH_SNAPSHOT_WINDOW_CAP
        );
        verify(googleApiFetcher, never())
            .streamSearchItems(anyString(), anyInt(), anyString(), any(), anyBoolean());
        verify(bookDataOrchestrator).persistBooksAsync(
            argThat(books -> books.size() == 24),
            eq("SEARCH")
        );
        verifyNoInteractions(googleBooksMapper);
    }

    @Test
    @DisplayName("search() should query Google as secondary fallback when Open Library underfills")
    void should_QueryGoogleSecondaryFallback_When_OpenLibraryUnderfills() {
        Book openLibraryOnly = buildOpenLibraryCandidate("OL-PRIMARY-1", "Open Primary One");

        when(bookSearchService.searchBooks("fallback", SearchPaginationService.SEARCH_SNAPSHOT_WINDOW_CAP))
            .thenReturn(List.of());
        when(openLibraryBookDataService.queryBooksByEverything(
            eq("fallback"), anyString(), eq(0), eq(SearchPaginationService.SEARCH_SNAPSHOT_WINDOW_CAP)))
            .thenReturn(Flux.just(openLibraryOnly));
        when(googleApiFetcher.isApiKeyAvailable()).thenReturn(true);
        when(googleApiFetcher.isGoogleFallbackEnabled()).thenReturn(false);
        when(googleApiFetcher.streamSearchItems(
            "fallback", SearchPaginationService.GOOGLE_SNAPSHOT_SUPPLEMENT_CAP, "newest", null, true))
            .thenReturn(Flux.just(googleVolumeNode("google-vol-2", "Google Secondary")));
        when(googleBooksMapper.map(argThat(node -> "google-vol-2".equals(node.path("id").asString("")))))
            .thenReturn(googleAggregate("GOOGLE-SECONDARY-1", "Google Secondary", "https://example.test/google-secondary.jpg"));

        SearchPaginationService openLibraryPrimaryService = fallbackEnabledService();
        SearchPaginationService.SearchPage page = openLibraryPrimaryService.search(searchRequest("fallback", 0, 2, "newest")).block();

        assertThat(page).isNotNull();
        assertThat(page.totalUnique()).isEqualTo(2);
        assertThat(page.pageItems()).extracting(Book::getId).containsExactlyInAnyOrder("OL-PRIMARY-1", "GOOGLE-SECONDARY-1");
        verify(googleApiFetcher, times(1)).streamSearchItems(
            "fallback", SearchPaginationService.GOOGLE_SNAPSHOT_SUPPLEMENT_CAP, "newest", null, true);
    }

    @Test
    @DisplayName("search() deduplicates Open Library ISBN-10 and Google ISBN-13 fallback rows")
    void should_DeduplicateExternalFallbackRows_When_IsbnFormatsAreEquivalent() {
        Book openLibraryCandidate = buildOpenLibraryCandidate("OL-ISBN-10", "Provider Primary Title");
        openLibraryCandidate.setAuthors(List.of("Open Library Author"));
        openLibraryCandidate.setIsbn10("0061120081");

        BookAggregate googleCandidate = BookAggregate.builder()
            .title("Provider Secondary Title")
            .authors(List.of("Google Author"))
            .isbn13("9780061120084")
            .identifiers(BookAggregate.ExternalIdentifiers.builder()
                .source("GOOGLE_BOOKS")
                .externalId("google-vol-isbn")
                .imageLinks(Map.of())
                .build())
            .build();

        when(bookSearchService.searchBooks("0061120081", SearchPaginationService.SEARCH_SNAPSHOT_WINDOW_CAP))
            .thenReturn(List.of());
        when(openLibraryBookDataService.queryBooksByEverything(
            eq("0061120081"), anyString(), eq(0), eq(SearchPaginationService.SEARCH_SNAPSHOT_WINDOW_CAP)))
            .thenReturn(Flux.just(openLibraryCandidate));
        when(googleApiFetcher.isApiKeyAvailable()).thenReturn(true);
        when(googleApiFetcher.isGoogleFallbackEnabled()).thenReturn(false);
        when(googleApiFetcher.streamSearchItems(
            "0061120081", SearchPaginationService.GOOGLE_SNAPSHOT_SUPPLEMENT_CAP, "newest", null, true))
            .thenReturn(Flux.just(googleVolumeNode("google-vol-isbn", "Provider Secondary Title")));
        when(googleBooksMapper.map(argThat(node -> "google-vol-isbn".equals(node.path("id").asString("")))))
            .thenReturn(googleCandidate);

        SearchPaginationService fallbackService = fallbackEnabledService();
        SearchPaginationService.SearchPage page = fallbackService.search(searchRequest("0061120081", 0, 2, "newest")).block();

        assertThat(page).isNotNull();
        assertThat(page.totalUnique()).isEqualTo(1);
        assertThat(page.pageItems()).extracting(Book::getId).containsExactly("OL-ISBN-10");
        verify(googleApiFetcher, times(1)).streamSearchItems(
            "0061120081", SearchPaginationService.GOOGLE_SNAPSHOT_SUPPLEMENT_CAP, "newest", null, true);
    }

    @Test
    @DisplayName("search() deduplicates fallback rows when one provider lacks ISBN metadata")
    void should_DeduplicateExternalFallbackRows_When_OneProviderOnlyHasTitleAuthorIdentity() {
        Book openLibraryCandidate = buildOpenLibraryCandidate("OL-TITLE-AUTHOR", "To Kill a Mockingbird");
        openLibraryCandidate.setAuthors(List.of("Harper Lee"));
        openLibraryCandidate.setIsbn10("0061120081");

        BookAggregate googleCandidate = BookAggregate.builder()
            .title("To Kill a Mockingbird")
            .authors(List.of("Harper Lee"))
            .identifiers(BookAggregate.ExternalIdentifiers.builder()
                .source("GOOGLE_BOOKS")
                .externalId("google-vol-title-author")
                .imageLinks(Map.of())
                .build())
            .build();

        when(bookSearchService.searchBooks("0061120081", SearchPaginationService.SEARCH_SNAPSHOT_WINDOW_CAP))
            .thenReturn(List.of());
        when(openLibraryBookDataService.queryBooksByEverything(
            eq("0061120081"), anyString(), eq(0), eq(SearchPaginationService.SEARCH_SNAPSHOT_WINDOW_CAP)))
            .thenReturn(Flux.just(openLibraryCandidate));
        when(googleApiFetcher.isApiKeyAvailable()).thenReturn(true);
        when(googleApiFetcher.isGoogleFallbackEnabled()).thenReturn(false);
        when(googleApiFetcher.streamSearchItems(
            "0061120081", SearchPaginationService.GOOGLE_SNAPSHOT_SUPPLEMENT_CAP, "newest", null, true))
            .thenReturn(Flux.just(googleVolumeNode("google-vol-title-author", "To Kill a Mockingbird")));
        when(googleBooksMapper.map(argThat(node -> "google-vol-title-author".equals(node.path("id").asString("")))))
            .thenReturn(googleCandidate);

        SearchPaginationService fallbackService = fallbackEnabledService();
        SearchPaginationService.SearchPage page = fallbackService.search(searchRequest("0061120081", 0, 2, "newest")).block();

        assertThat(page).isNotNull();
        assertThat(page.totalUnique()).isEqualTo(1);
        assertThat(page.pageItems()).extracting(Book::getId).containsExactly("OL-TITLE-AUTHOR");
        verify(googleApiFetcher, times(1)).streamSearchItems(
            "0061120081", SearchPaginationService.GOOGLE_SNAPSHOT_SUPPLEMENT_CAP, "newest", null, true);
    }

    @Test
    @DisplayName("search() preserves fallback editions when title-author matches but ISBN differs")
    void should_PreserveFallbackRows_When_TitleAuthorMatchesButIsbnDiffers() {
        Book openLibraryCandidate = buildOpenLibraryCandidate("OL-DIFFERENT-ISBN", "Same Title");
        openLibraryCandidate.setAuthors(List.of("Shared Author"));
        openLibraryCandidate.setIsbn13("9780306406157");

        BookAggregate googleCandidate = BookAggregate.builder()
            .title("Same Title")
            .authors(List.of("Shared Author"))
            .isbn13("9780132350884")
            .identifiers(BookAggregate.ExternalIdentifiers.builder()
                .source("GOOGLE_BOOKS")
                .externalId("google-vol-different-isbn")
                .imageLinks(Map.of())
                .build())
            .build();

        when(bookSearchService.searchBooks("same title", SearchPaginationService.SEARCH_SNAPSHOT_WINDOW_CAP))
            .thenReturn(List.of());
        when(openLibraryBookDataService.queryBooksByEverything(
            eq("same title"), anyString(), eq(0), eq(SearchPaginationService.SEARCH_SNAPSHOT_WINDOW_CAP)))
            .thenReturn(Flux.just(openLibraryCandidate));
        when(googleApiFetcher.isApiKeyAvailable()).thenReturn(true);
        when(googleApiFetcher.isGoogleFallbackEnabled()).thenReturn(false);
        when(googleApiFetcher.streamSearchItems(
            "same title", SearchPaginationService.GOOGLE_SNAPSHOT_SUPPLEMENT_CAP, "newest", null, true))
            .thenReturn(Flux.just(googleVolumeNode("google-vol-different-isbn", "Same Title")));
        when(googleBooksMapper.map(argThat(node -> "google-vol-different-isbn".equals(node.path("id").asString("")))))
            .thenReturn(googleCandidate);

        SearchPaginationService fallbackService = fallbackEnabledService();
        SearchPaginationService.SearchPage page = fallbackService.search(searchRequest("same title", 0, 2, "newest")).block();

        assertThat(page).isNotNull();
        assertThat(page.totalUnique()).isEqualTo(2);
        assertThat(page.pageItems())
            .extracting(Book::getId)
            .containsExactly("OL-DIFFERENT-ISBN", "google-vol-different-isbn");
    }

    @Test
    @DisplayName("search() does not add Open Library fallback duplicates for persisted title-author matches")
    void should_DeduplicateOpenLibraryFallback_When_PersistedBookMatchesTitleAndAuthor() {
        UUID postgresId = UUID.randomUUID();

        when(bookSearchService.searchBooks("john grisham", SearchPaginationService.SEARCH_SNAPSHOT_WINDOW_CAP)).thenReturn(List.of(
            new BookSearchService.SearchResult(postgresId, 1.0, "FULLTEXT")
        ));
        when(bookQueryRepository.fetchBookListItems(anyList())).thenReturn(List.of(
            buildListItem(
                postgresId,
                "The Widow",
                List.of("by John Grisham", "John Grisham"),
                600,
                900,
                true,
                "https://example.test/the-widow-postgres.jpg"
            )
        ));

        Book duplicateFallback = buildOpenLibraryCandidate("OL44328974W", "The Widow");
        duplicateFallback.setAuthors(List.of("John Grisham"));
        Book distinctFallback = buildOpenLibraryCandidate("OL37836170W", "Camino Ghosts");
        distinctFallback.setAuthors(List.of("John Grisham"));
        when(googleApiFetcher.isGoogleFallbackEnabled()).thenReturn(false);
        when(openLibraryBookDataService.queryBooksByEverything(
            eq("john grisham"), anyString(), eq(0), eq(SearchPaginationService.SEARCH_SNAPSHOT_WINDOW_CAP)))
            .thenReturn(Flux.just(duplicateFallback, distinctFallback));

        SearchPaginationService fallbackService = fallbackEnabledService();
        SearchPaginationService.SearchPage page = fallbackService.search(searchRequest("john grisham", 0, 2, "newest")).block();

        assertThat(page).isNotNull();
        assertThat(page.totalUnique()).isEqualTo(2);
        assertThat(page.pageItems())
            .extracting(Book::getId)
            .containsExactly(postgresId.toString(), "OL37836170W");
    }

    @Test
    @DisplayName("search() preserves Open Library description and page count metadata in fallback results")
    void should_PreserveOpenLibraryMetadata_When_FallbackResultsReturned() {
        Book openLibraryCandidate = buildOpenLibraryCandidate("OL-PRIMARY-1", "The Partner");
        openLibraryCandidate.setDescription("Full Open Library description text");
        openLibraryCandidate.setPageCount(416);
        openLibraryCandidate.setPublisher("Doubleday");
        openLibraryCandidate.setLanguage("eng");

        when(bookSearchService.searchBooks("john grisham", SearchPaginationService.SEARCH_SNAPSHOT_WINDOW_CAP))
            .thenReturn(List.of());
        when(googleApiFetcher.isGoogleFallbackEnabled()).thenReturn(false);
        when(openLibraryBookDataService.queryBooksByEverything(
            eq("john grisham"), anyString(), eq(0), eq(SearchPaginationService.SEARCH_SNAPSHOT_WINDOW_CAP)))
            .thenReturn(Flux.just(openLibraryCandidate));

        SearchPaginationService openLibraryPrimaryService = fallbackEnabledService();
        SearchPaginationService.SearchPage page = openLibraryPrimaryService.search(searchRequest("john grisham", 0, 1, "newest")).block();

        assertThat(page).isNotNull();
        assertThat(page.pageItems()).hasSize(1);
        Book first = page.pageItems().getFirst();
        assertThat(first.getDescription()).isEqualTo("Full Open Library description text");
        assertThat(first.getPageCount()).isEqualTo(416);
        assertThat(first.getPublisher()).isEqualTo("Doubleday");
        assertThat(first.getLanguage()).isEqualTo("eng");
    }

    @Test
    @DisplayName("search() should expose local Google admission denial instead of returning partial results")
    void should_ExposeAdmissionDenial_When_GoogleSecondaryIsLocallyRateLimited() {
        Book openLibraryOnly = buildOpenLibraryCandidate("OL-PRIMARY-1", "Open Primary One");

        when(bookSearchService.searchBooks("fallback", SearchPaginationService.SEARCH_SNAPSHOT_WINDOW_CAP))
            .thenReturn(List.of());
        when(openLibraryBookDataService.queryBooksByEverything(
            eq("fallback"), anyString(), eq(0), eq(SearchPaginationService.SEARCH_SNAPSHOT_WINDOW_CAP)))
            .thenReturn(Flux.just(openLibraryOnly));
        when(googleApiFetcher.isApiKeyAvailable()).thenReturn(true);
        when(googleApiFetcher.isGoogleFallbackEnabled()).thenReturn(false);
        when(googleApiFetcher.streamSearchItems(
            "fallback", SearchPaginationService.GOOGLE_SNAPSHOT_SUPPLEMENT_CAP, "newest", null, true))
            .thenReturn(Flux.error(mock(RequestNotPermitted.class)));

        SearchPaginationService openLibraryPrimaryService = fallbackEnabledService();
        assertThatThrownBy(() -> openLibraryPrimaryService
            .search(searchRequest("fallback", 0, 2, "newest"))
            .block())
            .isInstanceOf(RequestNotPermitted.class);
    }

    @Test
    @DisplayName("search() supplements an underfilled Postgres page and keeps non-color covers last")
    void should_MergeOpenLibraryCandidates_When_PostgresPageIsUnderfilled() {
        UUID postgresCoveredId = UUID.randomUUID();
        UUID postgresSuppressedId = UUID.randomUUID();

        when(bookSearchService.searchBooks("john grisham", SearchPaginationService.SEARCH_SNAPSHOT_WINDOW_CAP)).thenReturn(List.of(
            new BookSearchService.SearchResult(postgresCoveredId, 0.98, "FULLTEXT"),
            new BookSearchService.SearchResult(postgresSuppressedId, 0.88, "FULLTEXT")
        ));
        when(bookQueryRepository.fetchBookListItems(anyList())).thenReturn(List.of(
            buildListItem(postgresCoveredId, "Postgres Covered", 600, 900, true, "https://example.test/postgres-covered.jpg"),
            buildListItem(postgresSuppressedId, "Postgres Suppressed", 1200, 120, false, "https://example.test/postgres-wide.jpg?w=1200&h=120")
        ));

        Book openLibraryCandidate = buildOpenLibraryCandidate("OL-OPEN-1", "The Firm");
        openLibraryCandidate.setExternalImageUrl("https://covers.openlibrary.org/b/id/9330593-L.jpg");
        openLibraryCandidate.setCoverImageWidth(600);
        openLibraryCandidate.setCoverImageHeight(900);
        openLibraryCandidate.setIsCoverHighResolution(true);
        when(googleApiFetcher.isGoogleFallbackEnabled()).thenReturn(false);
        when(openLibraryBookDataService.queryBooksByEverything(
            eq("john grisham"), anyString(), eq(0), eq(SearchPaginationService.SEARCH_SNAPSHOT_WINDOW_CAP)))
            .thenReturn(Flux.just(openLibraryCandidate));

        SearchPaginationService augmentingService = fallbackEnabledService();
        SearchPaginationService.SearchPage page = augmentingService.search(searchRequest("john grisham", 0, 3, "relevance")).block();

        assertThat(page).isNotNull();
        assertThat(page.pageItems()).extracting(Book::getId)
            .containsExactly(postgresCoveredId.toString(), "OL-OPEN-1", postgresSuppressedId.toString());
        verify(googleApiFetcher, times(0)).streamSearchItems(anyString(), anyInt(), anyString(), any(), anyBoolean());
    }

    @Test
    @DisplayName("search() returns a resolved author query without starting metadata or provider searches")
    void should_ReturnPostgresPageWithoutProviderWork_When_AuthorQueryIsResolved() {
        UUID postgresId = UUID.randomUUID();

        when(bookSearchService.searchBooks("john grisham", SearchPaginationService.SEARCH_SNAPSHOT_WINDOW_CAP)).thenReturn(List.of(
            new BookSearchService.SearchResult(postgresId, 0.98, "FULLTEXT")
        ));
        when(bookQueryRepository.fetchBookListItems(anyList())).thenReturn(List.of(
            buildListItem(
                postgresId,
                "The Partner",
                List.of("John Grisham"),
                600,
                900,
                true,
                "https://covers.openlibrary.org/b/id/9323420-L.jpg"
            )
        ));

        SearchPaginationService metadataRefreshingService = fallbackEnabledService();
        SearchPaginationService.SearchPage page = metadataRefreshingService
            .search(searchRequest("john grisham", 0, 1, "relevance"))
            .block(Duration.ofSeconds(1));

        assertThat(page).isNotNull();
        assertThat(page.pageItems()).extracting(Book::getId).containsExactly(postgresId.toString());
        verify(openLibraryBookDataService, never()).queryBooksByEverything(anyString(), anyString());
        verify(openLibraryBookDataService, never())
            .queryBooksByEverything(
                "john grisham",
                "relevance",
                0,
                SearchPaginationService.SEARCH_SNAPSHOT_WINDOW_CAP
            );
        verify(bookDataOrchestrator, never()).persistBooksAsync(anyList(), anyString());
        verify(googleApiFetcher, times(0)).streamSearchItems(anyString(), anyInt(), anyString(), any(), anyBoolean());
    }

    @Test
    @DisplayName("search() uses unauthenticated Google fallback when API key is unavailable")
    void should_UseUnauthenticatedGoogleFallback_When_ApiKeyMissing() {
        when(bookSearchService.searchBooks(
            "distributed systems",
            SearchPaginationService.SEARCH_SNAPSHOT_WINDOW_CAP
        )).thenReturn(List.of());
        when(openLibraryBookDataService.queryBooksByEverything(
            eq("distributed systems"),
            anyString(),
            eq(0),
            eq(SearchPaginationService.SEARCH_SNAPSHOT_WINDOW_CAP)
        ))
            .thenReturn(Flux.empty());

        when(googleApiFetcher.isApiKeyAvailable()).thenReturn(false);
        when(googleApiFetcher.isGoogleFallbackEnabled()).thenReturn(true);
        when(googleApiFetcher.streamSearchItems(
            "distributed systems",
            SearchPaginationService.GOOGLE_SNAPSHOT_SUPPLEMENT_CAP,
            "relevance",
            null,
            false
        ))
            .thenReturn(Flux.just(googleVolumeNode("google-vol-unauth", "Pragmatic Distributed Systems")));
        when(googleBooksMapper.map(argThat(node -> "google-vol-unauth".equals(node.path("id").asString("")))))
            .thenReturn(googleAggregate("google-vol-unauth", "Pragmatic Distributed Systems", "https://example.test/google-unauth.jpg"));

        SearchPaginationService fallbackService = fallbackEnabledService();
        SearchPaginationService.SearchPage page = fallbackService.search(searchRequest("distributed systems", 0, 12, "author")).block();

        assertThat(page).isNotNull();
        assertThat(page.totalUnique()).isEqualTo(1);
        assertThat(page.pageItems()).extracting(Book::getId).containsExactly("google-vol-unauth");
        verify(googleApiFetcher, times(0))
            .streamSearchItems(
                "distributed systems",
                SearchPaginationService.GOOGLE_SNAPSHOT_SUPPLEMENT_CAP,
                "relevance",
                null,
                true
            );
        verify(googleApiFetcher, times(1))
            .streamSearchItems(
                "distributed systems",
                SearchPaginationService.GOOGLE_SNAPSHOT_SUPPLEMENT_CAP,
                "relevance",
                null,
                false
            );
    }

    @Test
    @DisplayName("search() returns Open Library and catalog results when both Google Books circuits are open")
    void should_DegradeGracefully_When_GoogleCircuitsAreOpen() {
        Book openLibraryOnly = buildOpenLibraryCandidate("OL-PRIMARY-OPEN", "Dune Messiah");

        when(bookSearchService.searchBooks("frank herbert", SearchPaginationService.SEARCH_SNAPSHOT_WINDOW_CAP))
            .thenReturn(List.of());
        when(openLibraryBookDataService.queryBooksByEverything(
            eq("frank herbert"), anyString(), eq(0), eq(SearchPaginationService.SEARCH_SNAPSHOT_WINDOW_CAP)))
            .thenReturn(Flux.just(openLibraryOnly));
        when(googleApiFetcher.isApiKeyAvailable()).thenReturn(true);
        when(googleApiFetcher.isGoogleFallbackEnabled()).thenReturn(true);
        when(googleApiFetcher.isFallbackAllowed()).thenReturn(false);
        when(googleApiFetcher.streamSearchItems(
            "frank herbert", SearchPaginationService.GOOGLE_SNAPSHOT_SUPPLEMENT_CAP, "relevance", null, true))
            .thenReturn(Flux.error(new net.findmybook.domain.book.BookDescriptionEnrichmentException(
                "Circuit breaker OPEN for authenticated Google Books search")));

        SearchPaginationService fallbackService = fallbackEnabledService();
        SearchPaginationService.SearchPage page = fallbackService
            .search(searchRequest("frank herbert", 0, 12, "relevance"))
            .block();

        assertThat(page).isNotNull();
        assertThat(page.totalUnique()).isEqualTo(1);
        assertThat(page.pageItems()).extracting(Book::getId).containsExactly("OL-PRIMARY-OPEN");
    }

    @Test
    @DisplayName("search() returns catalog and Open Library results when authenticated and unauthenticated Google calls fail")
    void should_DegradeGracefully_When_AllGoogleSearchTiersFailUpstream() {
        Book openLibraryOnly = buildOpenLibraryCandidate("OL-PRIMARY-429", "Children of Dune");

        when(bookSearchService.searchBooks("frank herbert", SearchPaginationService.SEARCH_SNAPSHOT_WINDOW_CAP))
            .thenReturn(List.of());
        when(openLibraryBookDataService.queryBooksByEverything(
            eq("frank herbert"), anyString(), eq(0), eq(SearchPaginationService.SEARCH_SNAPSHOT_WINDOW_CAP)))
            .thenReturn(Flux.just(openLibraryOnly));
        when(googleApiFetcher.isApiKeyAvailable()).thenReturn(true);
        when(googleApiFetcher.isGoogleFallbackEnabled()).thenReturn(true);
        when(googleApiFetcher.isFallbackAllowed()).thenReturn(true);
        when(googleApiFetcher.streamSearchItems(
            "frank herbert", SearchPaginationService.GOOGLE_SNAPSHOT_SUPPLEMENT_CAP, "relevance", null, true))
            .thenReturn(Flux.error(new IllegalStateException("Google API search failed: 429 Too Many Requests")));
        when(googleApiFetcher.streamSearchItems(
            "frank herbert", SearchPaginationService.GOOGLE_SNAPSHOT_SUPPLEMENT_CAP, "relevance", null, false))
            .thenReturn(Flux.error(new IllegalStateException("Google API fallback failed: 429 Too Many Requests")));

        SearchPaginationService fallbackService = fallbackEnabledService();
        SearchPaginationService.SearchPage page = fallbackService
            .search(searchRequest("frank herbert", 0, 12, "relevance"))
            .block();

        assertThat(page).isNotNull();
        assertThat(page.totalUnique()).isEqualTo(1);
        assertThat(page.pageItems()).extracting(Book::getId).containsExactly("OL-PRIMARY-429");
    }

    @Test
    @DisplayName("search() falls through to Google supplement when Open Library fails upstream")
    void should_FallThroughToGoogleSupplement_When_OpenLibraryFallbackFailsUpstream() {
        when(bookSearchService.searchBooks("octavia butler", SearchPaginationService.SEARCH_SNAPSHOT_WINDOW_CAP))
            .thenReturn(List.of());
        when(openLibraryBookDataService.queryBooksByEverything(
            eq("octavia butler"), anyString(), eq(0), eq(SearchPaginationService.SEARCH_SNAPSHOT_WINDOW_CAP)))
            .thenReturn(Flux.error(new IllegalStateException(
                "OpenLibrary fallback triggered for search 'octavia butler'",
                new ConnectException("Connection refused")
            )));
        when(googleApiFetcher.isApiKeyAvailable()).thenReturn(true);
        when(googleApiFetcher.isGoogleFallbackEnabled()).thenReturn(true);
        when(googleApiFetcher.streamSearchItems(
            "octavia butler", SearchPaginationService.GOOGLE_SNAPSHOT_SUPPLEMENT_CAP, "relevance", null, true))
            .thenReturn(Flux.just(googleVolumeNode("google-vol-ol-down", "Kindred")));
        when(googleBooksMapper.map(argThat(node -> "google-vol-ol-down".equals(node.path("id").asString("")))))
            .thenReturn(googleAggregate("GOOGLE-OL-DOWN", "Kindred", "https://example.test/kindred.jpg"));

        SearchPaginationService fallbackService = fallbackEnabledService();
        SearchPaginationService.SearchPage page = fallbackService
            .search(searchRequest("octavia butler", 0, 12, "relevance"))
            .block();

        assertThat(page).isNotNull();
        assertThat(page.totalUnique()).isEqualTo(1);
        assertThat(page.pageItems()).extracting(Book::getId).containsExactly("GOOGLE-OL-DOWN");
    }

    @Test
    @DisplayName("search() returns catalog or empty page when both Open Library and Google fallbacks are unavailable")
    void should_ReturnCatalogOrEmptyPage_When_BothOpenLibraryAndGoogleFallbacksAreUnavailable() {
        when(bookSearchService.searchBooks("ursula le guin", SearchPaginationService.SEARCH_SNAPSHOT_WINDOW_CAP))
            .thenReturn(List.of());
        when(openLibraryBookDataService.queryBooksByEverything(
            eq("ursula le guin"), anyString(), eq(0), eq(SearchPaginationService.SEARCH_SNAPSHOT_WINDOW_CAP)))
            .thenReturn(Flux.error(mock(CallNotPermittedException.class)));
        when(googleApiFetcher.isApiKeyAvailable()).thenReturn(true);
        when(googleApiFetcher.isGoogleFallbackEnabled()).thenReturn(true);
        when(googleApiFetcher.isFallbackAllowed()).thenReturn(false);
        when(googleApiFetcher.streamSearchItems(
            "ursula le guin", SearchPaginationService.GOOGLE_SNAPSHOT_SUPPLEMENT_CAP, "relevance", null, true))
            .thenReturn(Flux.error(new net.findmybook.domain.book.BookDescriptionEnrichmentException(
                "Circuit breaker OPEN for authenticated Google Books search")));

        SearchPaginationService fallbackService = fallbackEnabledService();
        SearchPaginationService.SearchPage page = fallbackService
            .search(searchRequest("ursula le guin", 0, 12, "relevance"))
            .block();

        assertThat(page).isNotNull();
        assertThat(page.totalUnique()).isZero();
        assertThat(page.pageItems()).isEmpty();
    }

    @Test
    @DisplayName("search() should expose local Open Library admission denial instead of swallowing it")
    void should_ExposeAdmissionDenial_When_OpenLibraryPrimaryIsLocallyRateLimited() {
        when(bookSearchService.searchBooks("fallback", SearchPaginationService.SEARCH_SNAPSHOT_WINDOW_CAP))
            .thenReturn(List.of());
        when(openLibraryBookDataService.queryBooksByEverything(
            eq("fallback"), anyString(), eq(0), eq(SearchPaginationService.SEARCH_SNAPSHOT_WINDOW_CAP)))
            .thenReturn(Flux.error(mock(RequestNotPermitted.class)));

        SearchPaginationService fallbackService = fallbackEnabledService();
        assertThatThrownBy(() -> fallbackService
            .search(searchRequest("fallback", 0, 12, "relevance"))
            .block())
            .isInstanceOf(RequestNotPermitted.class);
    }
}
