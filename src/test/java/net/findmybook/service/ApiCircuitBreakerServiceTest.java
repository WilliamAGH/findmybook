package net.findmybook.service;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;

import static org.assertj.core.api.Assertions.assertThat;

class ApiCircuitBreakerServiceTest {

    private static final ZoneId PACIFIC = ZoneId.of("America/Los_Angeles");

    private static final class MutableClock extends Clock {
        private Instant current;
        private final ZoneId zone;

        private MutableClock(Instant initial, ZoneId zone) {
            this.current = initial;
            this.zone = zone;
        }

        void advance(Duration delta) {
            this.current = this.current.plus(delta);
        }

        @Override
        public ZoneId getZone() {
            return zone;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this.zone.equals(zone) ? this : new MutableClock(current, zone);
        }

        @Override
        public Instant instant() {
            return current;
        }
    }

    @Test
    void should_BackOffBoundedExponentiallyAndResetOnSuccess_When_RateLimited() {
        MutableClock clock = new MutableClock(Instant.parse("2026-12-21T18:00:00Z"), PACIFIC);
        ApiCircuitBreakerService breaker = new ApiCircuitBreakerService(clock);

        assertThat(breaker.isApiCallAllowed()).isTrue();

        // First 429: opens for 2 minutes (not until Pacific midnight)
        breaker.recordRateLimitFailure();
        assertThat(breaker.isApiCallAllowed()).isFalse();
        assertThat(breaker.getCircuitStatus()).contains("Reopens At: 2026-12-21T18:02:00Z");

        clock.advance(Duration.ofSeconds(119));
        assertThat(breaker.isApiCallAllowed()).isFalse();

        clock.advance(Duration.ofSeconds(1));
        assertThat(breaker.isApiCallAllowed()).isTrue();

        // Second consecutive 429 after trial call: backs off 10 minutes
        breaker.recordRateLimitFailure();
        assertThat(breaker.isApiCallAllowed()).isFalse();
        clock.advance(Duration.ofMinutes(9));
        assertThat(breaker.isApiCallAllowed()).isFalse();
        clock.advance(Duration.ofMinutes(1));
        assertThat(breaker.isApiCallAllowed()).isTrue();

        // Third consecutive 429: backs off 30 minutes
        breaker.recordRateLimitFailure();
        assertThat(breaker.isApiCallAllowed()).isFalse();
        clock.advance(Duration.ofMinutes(29));
        assertThat(breaker.isApiCallAllowed()).isFalse();
        clock.advance(Duration.ofMinutes(1));
        assertThat(breaker.isApiCallAllowed()).isTrue();

        // Fourth consecutive 429: backs off capped at 2 hours
        breaker.recordRateLimitFailure();
        assertThat(breaker.isApiCallAllowed()).isFalse();
        clock.advance(Duration.ofMinutes(119));
        assertThat(breaker.isApiCallAllowed()).isFalse();
        clock.advance(Duration.ofMinutes(1));
        assertThat(breaker.isApiCallAllowed()).isTrue();

        // Successful trial resets consecutive escalation back to 2 minutes
        breaker.recordSuccess();
        breaker.recordRateLimitFailure();
        assertThat(breaker.isApiCallAllowed()).isFalse();
        clock.advance(Duration.ofMinutes(2));
        assertThat(breaker.isApiCallAllowed()).isTrue();
    }

    @Test
    void should_HonorAndClampRetryAfterHeaderHint_When_Provided() {
        MutableClock clock = new MutableClock(Instant.parse("2026-12-21T18:00:00Z"), PACIFIC);
        ApiCircuitBreakerService breaker = new ApiCircuitBreakerService(clock);

        breaker.recordFallbackRateLimitFailure(Duration.ofSeconds(90));
        assertThat(breaker.isFallbackAllowed()).isFalse();
        clock.advance(Duration.ofSeconds(89));
        assertThat(breaker.isFallbackAllowed()).isFalse();
        clock.advance(Duration.ofSeconds(1));
        assertThat(breaker.isFallbackAllowed()).isTrue();

        breaker.recordFallbackSuccess();

        // Extremely small Retry-After clamps to 30 seconds floor
        breaker.recordFallbackRateLimitFailure(Duration.ofSeconds(5));
        clock.advance(Duration.ofSeconds(29));
        assertThat(breaker.isFallbackAllowed()).isFalse();
        clock.advance(Duration.ofSeconds(1));
        assertThat(breaker.isFallbackAllowed()).isTrue();

        // Excessive Retry-After clamps to 2-hour ceiling
        breaker.recordFallbackRateLimitFailure(Duration.ofHours(12));
        clock.advance(Duration.ofMinutes(119));
        assertThat(breaker.isFallbackAllowed()).isFalse();
        clock.advance(Duration.ofMinutes(1));
        assertThat(breaker.isFallbackAllowed()).isTrue();
    }

    @Test
    void should_CapCooldownAtNextPacificMidnight() {
        // 23:55 PT on 2026-12-21 (UTC-8 => 2026-12-22T07:55:00Z), 5 minutes before midnight PT
        MutableClock clock = new MutableClock(Instant.parse("2026-12-22T07:55:00Z"), PACIFIC);
        ApiCircuitBreakerService breaker = new ApiCircuitBreakerService(clock);

        breaker.recordRateLimitFailure(Duration.ofMinutes(30));
        assertThat(breaker.isApiCallAllowed()).isFalse();

        clock.advance(Duration.ofMinutes(4));
        assertThat(breaker.isApiCallAllowed()).isFalse();

        clock.advance(Duration.ofMinutes(1));
        assertThat(breaker.isApiCallAllowed()).isTrue();
    }

    @Test
    void should_ParseRetryAfterHeaderFromSecondsAndRejectInvalidValues() {
        HttpHeaders numeric = new HttpHeaders();
        numeric.add(HttpHeaders.RETRY_AFTER, "75");
        assertThat(GoogleApiFetcher.parseRetryAfter(numeric)).isEqualTo(Duration.ofSeconds(75));

        HttpHeaders zero = new HttpHeaders();
        zero.add(HttpHeaders.RETRY_AFTER, "0");
        assertThat(GoogleApiFetcher.parseRetryAfter(zero)).isNull();

        HttpHeaders invalid = new HttpHeaders();
        invalid.add(HttpHeaders.RETRY_AFTER, "not-a-date");
        assertThat(GoogleApiFetcher.parseRetryAfter(invalid)).isNull();

        assertThat(GoogleApiFetcher.parseRetryAfter(null)).isNull();
    }
}
