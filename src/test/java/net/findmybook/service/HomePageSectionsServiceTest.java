package net.findmybook.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.Serializable;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.findmybook.dto.BookCard;
import net.findmybook.service.RecentBookViewRepository.BookViewAggregate;
import net.findmybook.service.RecentBookViewRepository.ViewWindow;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Verifies that homepage popular books come from the refreshed ranking rather than a per-request aggregate.
 */
class HomePageSectionsServiceTest {

    private static final String FIRST_BOOK_ID = "00000000-0000-0000-0000-000000000001";
    private static final String SECOND_BOOK_ID = "00000000-0000-0000-0000-000000000002";
    private static final String THIRD_BOOK_ID = "00000000-0000-0000-0000-000000000003";

    private RecentBookViewRepository recentBookViewRepository;
    private HomePageSectionsService homePageSectionsService;

    @BeforeEach
    void setUp() {
        recentBookViewRepository = mock(RecentBookViewRepository.class);
        BookSearchService bookSearchService = mock(BookSearchService.class);
        when(recentBookViewRepository.isEnabled()).thenReturn(true);
        when(bookSearchService.fetchBookCards(anyList())).thenAnswer(invocation -> {
            List<UUID> bookIds = invocation.getArgument(0);
            return bookIds.stream().map(bookId -> card(bookId.toString())).toList();
        });
        homePageSectionsService = new HomePageSectionsService(
            mock(RecentlyViewedService.class),
            recentBookViewRepository,
            mock(NewYorkTimesService.class),
            bookSearchService,
            mock(BookIdentifierResolver.class),
            mock(BookDataOrchestrator.class)
        );
    }

    @Test
    void should_ServeLastRefreshedRanking_When_ViewsChangeBetweenRefreshes() {
        when(recentBookViewRepository.fetchMostViewedBooks(eq(ViewWindow.LAST_30_DAYS),
            eq(HomePageSectionsService.POPULAR_RANKING_CAPACITY)))
            .thenReturn(List.of(aggregate(FIRST_BOOK_ID)))
            .thenReturn(List.of(aggregate(SECOND_BOOK_ID)));

        List<String> firstLoad = popularBookIds(8);
        List<String> loadBeforeRefresh = popularBookIds(8);
        homePageSectionsService.refreshPopularRankings();
        List<String> loadAfterRefresh = popularBookIds(8);

        assertThat(firstLoad).containsExactly(FIRST_BOOK_ID);
        assertThat(loadBeforeRefresh).containsExactly(FIRST_BOOK_ID);
        assertThat(loadAfterRefresh).containsExactly(SECOND_BOOK_ID);
    }

    @Test
    void should_ReturnTopRankedBooks_When_RequestAsksForFewerThanRanked() {
        when(recentBookViewRepository.fetchMostViewedBooks(eq(ViewWindow.LAST_30_DAYS),
            eq(HomePageSectionsService.POPULAR_RANKING_CAPACITY)))
            .thenReturn(List.of(aggregate(FIRST_BOOK_ID), aggregate(SECOND_BOOK_ID), aggregate(THIRD_BOOK_ID)));

        List<String> topTwo = popularBookIds(2);

        assertThat(topTwo).containsExactly(FIRST_BOOK_ID, SECOND_BOOK_ID);
    }

    @Test
    void should_RefreshRemainingWindows_When_OneWindowFails() {
        when(recentBookViewRepository.fetchMostViewedBooks(eq(ViewWindow.LAST_30_DAYS),
            eq(HomePageSectionsService.POPULAR_RANKING_CAPACITY)))
            .thenReturn(List.of(aggregate(FIRST_BOOK_ID)))
            .thenThrow(new IllegalStateException("aggregate failed"));
        when(recentBookViewRepository.fetchMostViewedBooks(eq(ViewWindow.LAST_90_DAYS),
            eq(HomePageSectionsService.POPULAR_RANKING_CAPACITY)))
            .thenReturn(List.of(aggregate(FIRST_BOOK_ID)))
            .thenReturn(List.of(aggregate(SECOND_BOOK_ID)));
        homePageSectionsService.refreshPopularRankings();

        Throwable refreshFailure = catchThrowable(homePageSectionsService::refreshPopularRankings);

        assertThat(refreshFailure).isInstanceOf(IllegalStateException.class)
            .hasRootCauseMessage("aggregate failed");
        assertThat(popularBookIds(ViewWindow.LAST_30_DAYS, 8)).containsExactly(FIRST_BOOK_ID);
        assertThat(popularBookIds(ViewWindow.LAST_90_DAYS, 8)).containsExactly(SECOND_BOOK_ID);
    }

    private List<String> popularBookIds(int maxPopularBooks) {
        return popularBookIds(ViewWindow.LAST_30_DAYS, maxPopularBooks);
    }

    private List<String> popularBookIds(ViewWindow viewWindow, int maxPopularBooks) {
        return homePageSectionsService.loadPopularBooks(viewWindow, maxPopularBooks)
            .block()
            .stream()
            .map(BookCard::id)
            .toList();
    }

    private static BookViewAggregate aggregate(String bookId) {
        return new BookViewAggregate(bookId, 1L, Instant.EPOCH);
    }

    private static BookCard card(String bookId) {
        String coverUrl = "https://covers.openlibrary.org/b/id/" + bookId + "-L.jpg";
        return new BookCard(bookId, bookId, "Title " + bookId, List.of("Author"), coverUrl,
            "covers/" + bookId, coverUrl, 4.5, 100, Map.<String, Serializable>of());
    }
}
