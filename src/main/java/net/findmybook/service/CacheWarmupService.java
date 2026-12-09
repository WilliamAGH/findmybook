package net.findmybook.service;

import net.findmybook.application.page.PublicPagePayloadUseCase;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Keeps the homepage's data ready before visitors ask for it.
 *
 * <p>The popular-book rankings aggregate every view event in their window, and the bestseller
 * shelf reads a cached NYT list. Both are computed here as soon as the scheduler starts and
 * every 15 minutes after the previous run finishes, so a homepage request reads cached results
 * instead of running those queries inside its 3-second shelf deadline. A failed run throws;
 * Spring's scheduler logs it and the next run retries without stopping the application.</p>
 */
@Service
public class CacheWarmupService {
    private static final Logger log = LoggerFactory.getLogger(CacheWarmupService.class);

    private static final Duration HOMEPAGE_WARMUP_DEADLINE = Duration.ofSeconds(30);
    private static final long HOMEPAGE_WARMUP_INTERVAL_MINUTES = 15;

    private final HomePageSectionsService homePageSectionsService;
    private final PublicPagePayloadUseCase publicPagePayloadUseCase;

    /**
     * Creates the warmup service.
     *
     * @param homePageSectionsService owner of the cached popular-book rankings
     * @param publicPagePayloadUseCase homepage payload loader whose shelves the warmup fills
     */
    public CacheWarmupService(HomePageSectionsService homePageSectionsService,
                              PublicPagePayloadUseCase publicPagePayloadUseCase) {
        this.homePageSectionsService = homePageSectionsService;
        this.publicPagePayloadUseCase = publicPagePayloadUseCase;
    }

    /**
     * Recomputes every popular-book ranking, then loads the homepage payload so its cached
     * shelves are filled with exactly the entries homepage requests read.
     */
    @Scheduled(fixedDelay = HOMEPAGE_WARMUP_INTERVAL_MINUTES, timeUnit = TimeUnit.MINUTES)
    public void scheduledHomepageRefresh() {
        homePageSectionsService.refreshPopularRankings();
        var homePayload = publicPagePayloadUseCase.loadHomePayload(null, null, false)
            .block(HOMEPAGE_WARMUP_DEADLINE);
        int bestsellerCount = homePayload != null ? homePayload.currentBestsellers().size() : 0;
        log.info("Warmed homepage caches: popular rankings for every window and {} bestsellers", bestsellerCount);
    }
}
