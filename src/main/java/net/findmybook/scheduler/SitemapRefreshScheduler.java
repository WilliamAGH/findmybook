package net.findmybook.scheduler;

import net.findmybook.config.SitemapProperties;
import net.findmybook.model.Book;
import net.findmybook.service.BookSitemapService;
import net.findmybook.service.SitemapService;
import net.findmybook.service.SitemapService.BookSitemapItem;
import net.findmybook.service.image.S3BookCoverService;
import net.findmybook.util.PagingUtils;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ThreadLocalRandom;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Consolidated sitemap refresh job that warms Postgres queries, persists S3 artifacts, and hydrates external data.
 */
@Component
public class SitemapRefreshScheduler {
    private static final Logger log = LoggerFactory.getLogger(SitemapRefreshScheduler.class);


    private final SitemapProperties sitemapProperties;
    private final BookSitemapService bookSitemapService;
    private final SitemapService sitemapService;
    private final ObjectProvider<S3BookCoverService> coverServiceProvider;

    public SitemapRefreshScheduler(SitemapProperties sitemapProperties,
                                   BookSitemapService bookSitemapService,
                                   SitemapService sitemapService,
                                   ObjectProvider<S3BookCoverService> coverServiceProvider) {
        this.sitemapProperties = sitemapProperties;
        this.bookSitemapService = bookSitemapService;
        this.sitemapService = sitemapService;
        this.coverServiceProvider = coverServiceProvider;
    }

    @Scheduled(cron = "${sitemap.scheduler-cron:0 15 * * * *}")
    public void refreshSitemapArtifacts() {
        if (!sitemapProperties.isSchedulerEnabled()) {
            log.debug("Sitemap refresh scheduler skipped – disabled via configuration.");
            return;
        }

        int maxJitterSeconds = sitemapProperties.getSchedulerJitterSeconds();
        long jitterSeconds = maxJitterSeconds > 0
                ? ThreadLocalRandom.current().nextLong(0, maxJitterSeconds + 1L)
                : 0L;
        if (jitterSeconds > 0) {
            log.debug("Sitemap refresh applying startup jitter: {}s", jitterSeconds);
            try {
                Thread.sleep(jitterSeconds * 1000L);
            } catch (InterruptedException _) {
                Thread.currentThread().interrupt();
            }
        }

        Instant start = Instant.now();
        log.info("Sitemap refresh scheduler started.");

        boolean cachesCleared = sitemapService.refreshSitemapCachesIfDatasetChanged();
        sitemapService.getOverview();
        sitemapService.getAuthorsByLetter("A", 1);
        sitemapService.getBooksByLetter("A", 1);

        BookSitemapService.SnapshotSyncResult snapshotResult = bookSitemapService.synchronizeSnapshot();
        List<BookSitemapItem> books = snapshotResult.snapshot().books();

        if (cachesCleared) {
            sitemapService.getBooksXmlPageCount();
            sitemapService.getBookSitemapPageMetadata();
            sitemapService.getAuthorSitemapPageMetadata();
        }

        int coverSampleSize = PagingUtils.atLeast(sitemapProperties.getSchedulerCoverSampleSize(), 0);

        int coverWarmups = warmCoverAssets(books, coverSampleSize);

        Duration elapsed = Duration.between(start, Instant.now());
        log.info("Sitemap refresh scheduler finished in {}s (books={}, s3Upload={}, coverWarmups={}, cachesRefreshed={}).",
                elapsed.toSeconds(),
                books.size(),
                snapshotResult.uploaded(),
                coverWarmups,
                cachesCleared);
    }

    private int warmCoverAssets(List<BookSitemapItem> candidates, int limit) {
        if (candidates == null || candidates.isEmpty() || limit <= 0) {
            return 0;
        }
        S3BookCoverService coverService = coverServiceProvider.getIfAvailable();
        if (coverService == null) {
            log.debug("Skipping cover warmup – S3BookCoverService not available.");
            return 0;
        }

        List<BookSitemapItem> slice = candidates.stream().limit(limit).toList();
        int successes = 0;
        for (BookSitemapItem item : slice) {
            Book book = new Book();
            book.setId(item.bookId());
            book.setTitle(item.title());
            Optional<?> result = coverService.fetchCover(book).join();
            if (result.isPresent()) {
                successes++;
            }
        }
        return successes;
    }
}
