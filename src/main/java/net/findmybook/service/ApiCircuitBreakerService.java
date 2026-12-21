/**
 * Centralizes runtime guards for Google Books API usage.
 *
 * <p>The service backs off authenticated and unauthenticated quota guards with bounded exponential
 * cooldowns (honoring upstream {@code Retry-After} hints when present) instead of locking a route
 * until Pacific midnight on the first HTTP 429 response.</p>
 */
package net.findmybook.service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * Keeps each Google Books quota guard internally consistent while requests arrive concurrently.
 */
@Service
public class ApiCircuitBreakerService {
    private static final Logger log = LoggerFactory.getLogger(ApiCircuitBreakerService.class);

    private static final ZoneId QUOTA_RESET_TIMEZONE = ZoneId.of("America/Los_Angeles");
    private static final int FAILURE_THRESHOLD = 1;
    private static final Duration MIN_RETRY_AFTER_COOLDOWN = Duration.ofSeconds(30);
    private static final Duration MAX_COOLDOWN = Duration.ofHours(2);
    private static final List<Duration> RATE_LIMIT_BACKOFF_STEPS = List.of(
        Duration.ofMinutes(2),
        Duration.ofMinutes(10),
        Duration.ofMinutes(30),
        MAX_COOLDOWN
    );

    private final Clock clock;
    private final AtomicReference<CircuitSnapshot> authenticatedCircuit =
            new AtomicReference<>(CircuitSnapshot.closed());
    private final AtomicReference<CircuitSnapshot> fallbackCircuit =
            new AtomicReference<>(CircuitSnapshot.closed());

    /**
     * Constructs the circuit breaker using the Pacific Time system clock.
     */
    @Autowired
    public ApiCircuitBreakerService() {
        this(Clock.system(QUOTA_RESET_TIMEZONE));
    }

    ApiCircuitBreakerService(Clock clock) {
        Objects.requireNonNull(clock, "clock must not be null");
        this.clock = QUOTA_RESET_TIMEZONE.equals(clock.getZone()) ? clock : clock.withZone(QUOTA_RESET_TIMEZONE);
    }

    /**
     * Checks whether authenticated Google Books API calls are allowed.
     *
     * @return {@code true} when the authenticated circuit is closed or ready for a trial call
     */
    public boolean isApiCallAllowed() {
        return isApiCallAllowed(clock.instant());
    }

    boolean isApiCallAllowed(LocalDate nowPacific) {
        Objects.requireNonNull(nowPacific, "nowPacific must not be null");
        return isApiCallAllowed(nowPacific.atStartOfDay(QUOTA_RESET_TIMEZONE).toInstant());
    }

    boolean isApiCallAllowed(Instant now) {
        return isCircuitCallAllowed(
                authenticatedCircuit,
                now,
                "Circuit breaker AUTO-RESET after rate-limit cooldown - allowing trial authenticated call. State: CLOSED",
                "Circuit breaker is OPEN - skipping authenticated API call during cooldown"
        );
    }

    /**
     * Determines whether unauthenticated fallback calls are permitted.
     *
     * @return {@code true} when the fallback circuit is closed or ready for a trial call
     */
    public boolean isFallbackAllowed() {
        return isFallbackAllowed(clock.instant());
    }

    boolean isFallbackAllowed(LocalDate nowPacific) {
        Objects.requireNonNull(nowPacific, "nowPacific must not be null");
        return isFallbackAllowed(nowPacific.atStartOfDay(QUOTA_RESET_TIMEZONE).toInstant());
    }

    boolean isFallbackAllowed(Instant now) {
        return isCircuitCallAllowed(
                fallbackCircuit,
                now,
                "Fallback circuit AUTO-RESET after rate-limit cooldown - allowing trial unauthenticated call. State: CLOSED",
                "Fallback circuit is OPEN - skipping unauthenticated API call during cooldown"
        );
    }

    /**
     * Records a successful authenticated Google Books API call and resets consecutive backoff.
     */
    public void recordSuccess() {
        resetFailuresWhenClosed(authenticatedCircuit);
    }

    /**
     * Records a successful unauthenticated Google Books fallback call and resets consecutive backoff.
     */
    public void recordFallbackSuccess() {
        resetFailuresWhenClosed(fallbackCircuit);
    }

    /**
     * Records an authenticated Google Books API rate-limit response.
     */
    public void recordRateLimitFailure() {
        recordRateLimitFailure((Duration) null);
    }

    /**
     * Records an authenticated Google Books API rate-limit response with an optional {@code Retry-After} hint.
     *
     * @param retryAfterHint optional upstream retry delay parsed from the HTTP 429 response
     */
    public void recordRateLimitFailure(Duration retryAfterHint) {
        recordRateLimitFailure(clock.instant(), retryAfterHint);
    }

    void recordRateLimitFailure(LocalDateTime failureTime) {
        Objects.requireNonNull(failureTime, "failureTime must not be null");
        recordRateLimitFailure(failureTime.atZone(QUOTA_RESET_TIMEZONE).toInstant(), null);
    }

    void recordRateLimitFailure(Instant failureInstant, Duration retryAfterHint) {
        recordRateLimitFailure(
                authenticatedCircuit,
                failureInstant,
                retryAfterHint,
                "Recorded rate limit failure #{} at {} PT",
                "Circuit breaker OPENED due to rate limit (429) - backing off authenticated API calls for {}s until {} (consecutive opens: {})"
        );
    }

    /**
     * Records an unauthenticated Google Books fallback rate-limit response.
     */
    public void recordFallbackRateLimitFailure() {
        recordFallbackRateLimitFailure((Duration) null);
    }

    /**
     * Records an unauthenticated Google Books fallback rate-limit response with an optional {@code Retry-After} hint.
     *
     * @param retryAfterHint optional upstream retry delay parsed from the HTTP 429 response
     */
    public void recordFallbackRateLimitFailure(Duration retryAfterHint) {
        recordFallbackRateLimitFailure(clock.instant(), retryAfterHint);
    }

    void recordFallbackRateLimitFailure(LocalDateTime failureTime) {
        Objects.requireNonNull(failureTime, "failureTime must not be null");
        recordFallbackRateLimitFailure(failureTime.atZone(QUOTA_RESET_TIMEZONE).toInstant(), null);
    }

    void recordFallbackRateLimitFailure(Instant failureInstant, Duration retryAfterHint) {
        recordRateLimitFailure(
                fallbackCircuit,
                failureInstant,
                retryAfterHint,
                "Recorded fallback rate limit failure #{} at {} PT",
                "Fallback circuit OPENED due to rate limit (429) - backing off unauthenticated API calls for {}s until {} (consecutive opens: {})"
        );
    }

    /**
     * Records a non-rate-limit failure without opening the authenticated circuit.
     */
    public void recordGeneralFailure() {
        LocalDateTime failureTime = LocalDateTime.ofInstant(clock.instant(), QUOTA_RESET_TIMEZONE);
        authenticatedCircuit.updateAndGet(snapshot -> snapshot.withLastFailure(failureTime));
        log.debug("Recorded general API failure at {} PT (does not affect circuit breaker)", failureTime);
    }

    /**
     * Records a non-rate-limit failure without opening the fallback circuit.
     */
    public void recordFallbackGeneralFailure() {
        LocalDateTime failureTime = LocalDateTime.ofInstant(clock.instant(), QUOTA_RESET_TIMEZONE);
        fallbackCircuit.updateAndGet(snapshot -> snapshot.withLastFailure(failureTime));
        log.debug("Recorded fallback general API failure at {} PT (does not affect fallback circuit breaker)", failureTime);
    }

    /**
     * Returns a human-readable snapshot for operational diagnostics.
     *
     * @return authenticated and fallback circuit state
     */
    public String getCircuitStatus() {
        CircuitSnapshot authenticated = authenticatedCircuit.get();
        CircuitSnapshot fallback = fallbackCircuit.get();
        Instant now = clock.instant();
        LocalDate nowPacificDate = LocalDate.ofInstant(now, QUOTA_RESET_TIMEZONE);

        StringBuilder status = new StringBuilder();
        appendCircuitStatus(status, "Circuit State", "Failures", "Last Failure", "Open Since PT Date", authenticated, now, nowPacificDate);
        status.append(" | ");
        appendCircuitStatus(
                status,
                "Fallback State",
                "Fallback Failures",
                "Fallback Last Failure",
                "Fallback Open Since PT Date",
                fallback,
                now,
                nowPacificDate
        );
        return status.toString();
    }

    /**
     * Manually resets both circuit guards for operational recovery.
     */
    public void reset() {
        authenticatedCircuit.set(CircuitSnapshot.closed());
        fallbackCircuit.set(CircuitSnapshot.closed());
        log.info("Circuit breaker manually reset to CLOSED state");
    }

    private boolean isCircuitCallAllowed(AtomicReference<CircuitSnapshot> circuit,
                                         Instant now,
                                         String resetMessage,
                                         String openMessage) {
        Objects.requireNonNull(now, "now must not be null");
        LocalDate nowPacific = LocalDate.ofInstant(now, QUOTA_RESET_TIMEZONE);
        while (true) {
            CircuitSnapshot snapshot = circuit.get();
            if (snapshot.state() == CircuitState.CLOSED) {
                return true;
            }
            if (snapshot.canResetAt(now, nowPacific)) {
                CircuitSnapshot next = snapshot.reopenedAfterCooldown(nowPacific);
                if (circuit.compareAndSet(snapshot, next)) {
                    log.info(resetMessage);
                    return true;
                }
                continue;
            }
            log.debug(openMessage);
            return false;
        }
    }

    private void resetFailuresWhenClosed(AtomicReference<CircuitSnapshot> circuit) {
        while (true) {
            CircuitSnapshot snapshot = circuit.get();
            if (snapshot.state() == CircuitState.OPEN) {
                return;
            }
            if (circuit.compareAndSet(snapshot, CircuitSnapshot.closed())) {
                return;
            }
        }
    }

    private void recordRateLimitFailure(AtomicReference<CircuitSnapshot> circuit,
                                        Instant failureInstant,
                                        Duration retryAfterHint,
                                        String failureMessage,
                                        String openedMessage) {
        Objects.requireNonNull(failureInstant, "failureInstant must not be null");
        LocalDateTime failureTime = LocalDateTime.ofInstant(failureInstant, QUOTA_RESET_TIMEZONE);
        while (true) {
            CircuitSnapshot previous = circuit.get();
            CircuitSnapshot updated = previous.withRateLimitFailure(failureInstant, failureTime, retryAfterHint);
            if (!circuit.compareAndSet(previous, updated)) {
                continue;
            }
            log.warn(failureMessage, updated.failureCount(), failureTime);
            if (updated.openedComparedTo(previous)) {
                long cooldownSeconds = updated.reopenAt() == null
                    ? 0L
                    : Math.max(0L, Duration.between(failureInstant, updated.reopenAt()).toSeconds());
                log.warn(openedMessage, cooldownSeconds, updated.reopenAt(), updated.consecutiveRateLimitOpens());
            }
            return;
        }
    }

    private static Duration resolveCooldown(int consecutiveOpens, Duration retryAfterHint, Instant failureInstant, LocalDate failureDate) {
        Duration chosen;
        if (retryAfterHint != null && !retryAfterHint.isZero() && !retryAfterHint.isNegative()) {
            if (retryAfterHint.compareTo(MIN_RETRY_AFTER_COOLDOWN) < 0) {
                chosen = MIN_RETRY_AFTER_COOLDOWN;
            } else if (retryAfterHint.compareTo(MAX_COOLDOWN) > 0) {
                chosen = MAX_COOLDOWN;
            } else {
                chosen = retryAfterHint;
            }
        } else {
            int stepIndex = Math.min(Math.max(consecutiveOpens - 1, 0), RATE_LIMIT_BACKOFF_STEPS.size() - 1);
            chosen = RATE_LIMIT_BACKOFF_STEPS.get(stepIndex);
        }
        Instant nextPacificMidnight = failureDate.plusDays(1).atStartOfDay(QUOTA_RESET_TIMEZONE).toInstant();
        Duration untilMidnight = Duration.between(failureInstant, nextPacificMidnight);
        if (untilMidnight.isPositive() && chosen.compareTo(untilMidnight) > 0) {
            return untilMidnight;
        }
        return chosen;
    }

    private void appendCircuitStatus(StringBuilder status,
                                     String stateLabel,
                                     String failuresLabel,
                                     String lastFailureLabel,
                                     String openDateLabel,
                                     CircuitSnapshot snapshot,
                                     Instant now,
                                     LocalDate nowPacificDate) {
        status.append(stateLabel).append(": ").append(snapshot.state());
        status.append(", ").append(failuresLabel).append(": ").append(snapshot.failureCount());
        if (snapshot.lastFailureTime() != null) {
            status.append(", ").append(lastFailureLabel).append(": ").append(snapshot.lastFailureTime()).append(" PT");
        }
        if (snapshot.openDate() != null) {
            status.append(", ").append(openDateLabel).append(": ").append(snapshot.openDate());
            status.append(", Current PT Date: ").append(nowPacificDate);
            if (snapshot.state() == CircuitState.OPEN && snapshot.reopenAt() != null && now.isBefore(snapshot.reopenAt())) {
                status.append(", Reopens At: ").append(snapshot.reopenAt());
            }
        }
    }

    private enum CircuitState {
        CLOSED,
        OPEN
    }

    private record CircuitSnapshot(CircuitState state,
                                   int failureCount,
                                   int consecutiveRateLimitOpens,
                                   LocalDateTime lastFailureTime,
                                   LocalDate openDate,
                                   Instant reopenAt) {

        private static CircuitSnapshot closed() {
            return new CircuitSnapshot(CircuitState.CLOSED, 0, 0, null, null, null);
        }

        private boolean canResetAt(Instant now, LocalDate nowPacific) {
            if (state != CircuitState.OPEN) {
                return false;
            }
            if (openDate != null && nowPacific.isAfter(openDate)) {
                return true;
            }
            return reopenAt != null && !now.isBefore(reopenAt);
        }

        private CircuitSnapshot reopenedAfterCooldown(LocalDate nowPacific) {
            if (openDate != null && nowPacific.isAfter(openDate)) {
                return closed();
            }
            return new CircuitSnapshot(CircuitState.CLOSED, 0, consecutiveRateLimitOpens, lastFailureTime, null, null);
        }

        private CircuitSnapshot withLastFailure(LocalDateTime failureTime) {
            return new CircuitSnapshot(state, failureCount, consecutiveRateLimitOpens, failureTime, openDate, reopenAt);
        }

        private CircuitSnapshot withRateLimitFailure(Instant failureInstant,
                                                     LocalDateTime failureTime,
                                                     Duration retryAfterHint) {
            LocalDate failureDate = failureTime.toLocalDate();
            int updatedFailureCount = failureCount + 1;
            boolean alreadyExpired = state == CircuitState.OPEN && canResetAt(failureInstant, failureDate);
            boolean opensFromClosed = (state == CircuitState.CLOSED || alreadyExpired)
                && updatedFailureCount >= FAILURE_THRESHOLD;
            if (opensFromClosed) {
                int baseOpens = (openDate != null && failureDate.isAfter(openDate)) ? 0 : consecutiveRateLimitOpens;
                int updatedConsecutiveOpens = baseOpens + 1;
                Duration cooldown = resolveCooldown(updatedConsecutiveOpens, retryAfterHint, failureInstant, failureDate);
                return new CircuitSnapshot(
                    CircuitState.OPEN,
                    alreadyExpired ? FAILURE_THRESHOLD : updatedFailureCount,
                    updatedConsecutiveOpens,
                    failureTime,
                    failureDate,
                    failureInstant.plus(cooldown)
                );
            }
            return new CircuitSnapshot(state, updatedFailureCount, consecutiveRateLimitOpens, failureTime, openDate, reopenAt);
        }

        private boolean openedComparedTo(CircuitSnapshot previous) {
            return state == CircuitState.OPEN
                && (previous.state() != CircuitState.OPEN || !Objects.equals(reopenAt, previous.reopenAt()));
        }
    }
}
