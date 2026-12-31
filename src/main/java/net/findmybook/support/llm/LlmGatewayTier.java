package net.findmybook.support.llm;

import com.openai.core.http.Headers;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.Optional;

/**
 * LLM-gateway priority class applied to outbound model calls via the {@code X-Tier} header.
 *
 * <p>The upstream gateway reserves separate queues and concurrency budgets per tier.
 * Live, user-facing render paths must select
 * {@link #LIVE_RENDER} so they land in a reserved-concurrency queue with a short timeout;
 * scheduler, backfill, and background queue work must select {@link #BACKGROUND_BATCH} so it
 * occupies the long-queue batch pool without competing with user requests. This enum applies to
 * every outbound gateway call — embeddings, chat completions, responses — so one header token
 * governs routing uniformly.</p>
 */
public enum LlmGatewayTier {

    /**
     * Live, user-facing render path. Maps to gateway tier {@code production-z} (priority 4,
     * reserved concurrency 1, queue depth 20, queue timeout 30s).
     */
    LIVE_RENDER("production-z", "live", 105L, 8192L, 2),

    /**
     * Non-urgent background work (scheduler, demand queue, upsert event, backfill, ingestion
     * coordinator). Maps to gateway tier {@code batch} (priority 9, reserved concurrency 0,
     * queue depth 50, queue timeout 600s).
     */
    BACKGROUND_BATCH("batch", "batch", 720L, 8192L, 3);

    /** HTTP header name the gateway expects on outbound calls. */
    public static final String HEADER_NAME = "X-Tier";
    /** HTTP header conveying the caller's remaining end-to-end budget in milliseconds. */
    public static final String CALLER_BUDGET_HEADER = "X-LGW-Caller-Budget-Ms";
    /** HTTP header conveying the caller's first-byte budget in decimal seconds. */
    public static final String FIRST_BYTE_BUDGET_HEADER = "X-LGW-First-Byte-Budget-S";
    /** HTTP response header sent by the gateway when callers must not retry a failed request. */
    public static final String SHOULD_RETRY_HEADER = "x-should-retry";

    private static final Duration CALLER_BUDGET_HEADROOM = Duration.ofSeconds(1);
    private static final int CALLER_BUDGET_HEADROOM_DIVISOR = 2;
    private static final int MILLISECONDS_PER_SECOND_SCALE = 3;

    private final String headerValue;
    private final String workloadValue;
    private final long callTimeoutSeconds;
    private final long maxCompletionTokens;
    private final int maxGenerationAttempts;

    LlmGatewayTier(
        String headerValue,
        String workloadValue,
        long callTimeoutSeconds,
        long maxCompletionTokens,
        int maxGenerationAttempts
    ) {
        this.headerValue = headerValue;
        this.workloadValue = workloadValue;
        this.callTimeoutSeconds = callTimeoutSeconds;
        this.maxCompletionTokens = maxCompletionTokens;
        this.maxGenerationAttempts = maxGenerationAttempts;
    }

    /**
     * Returns the literal value sent in the {@code X-Tier} header.
     *
     * @return gateway tier token
     */
    public String headerValue() {
        return headerValue;
    }

    /**
     * Returns the stable workload suffix used for gateway cost attribution.
     *
     * @return workload tier token
     */
    public String workloadValue() {
        return workloadValue;
    }

    /**
     * Returns the per-call timeout budget for this tier's queue admission plus one model
     * completion. Live callers cap attempts to this budget; background callers extend shorter
     * provider defaults to it.
     *
     * @return end-to-end timeout budget in seconds
     */
    public long callTimeoutSeconds() {
        return callTimeoutSeconds;
    }

    /**
     * Resolves the effective request or read timeout in seconds for this tier: live calls cap at
     * {@link #callTimeoutSeconds()}, while background calls extend shorter defaults to cover queue wait.
     *
     * @param configuredTimeoutSeconds configured provider timeout in seconds
     * @return effective timeout in seconds
     */
    public long effectiveTimeoutSeconds(long configuredTimeoutSeconds) {
        return this == LIVE_RENDER
            ? Math.min(configuredTimeoutSeconds, callTimeoutSeconds)
            : Math.max(configuredTimeoutSeconds, callTimeoutSeconds);
    }

    /**
     * Returns the completion budget for gateway inference through this tier. The budget
     * includes provider-side reasoning tokens, so it intentionally exceeds the small JSON payload
     * rendered to callers. Consumers must still require an explicit {@code stop} finish reason.
     *
     * @return maximum completion tokens accepted from the model
     */
    public long maxCompletionTokens() {
        return maxCompletionTokens;
    }

    /**
     * Returns the application-level generation-attempt budget for this tier. The same value owns
     * retry behavior and any outer deadline derived from worst-case model-call duration.
     *
     * @return maximum application-level generation attempts
     */
    public int maxGenerationAttempts() {
        return maxGenerationAttempts;
    }

    /**
     * Formats {@value #CALLER_BUDGET_HEADER} from a positive caller timeout, holding back bounded
     * return headroom (at most half the timeout) so the gateway stops before the client disconnects.
     *
     * @param requestTimeout caller-owned whole-request timeout
     * @return positive millisecond budget header value, or empty when timeout is non-positive
     */
    public static Optional<String> callerBudgetMillis(Duration requestTimeout) {
        if (requestTimeout == null || requestTimeout.isZero() || requestTimeout.isNegative()) {
            return Optional.empty();
        }
        Duration halfTimeout = requestTimeout.dividedBy(CALLER_BUDGET_HEADROOM_DIVISOR);
        Duration headroom = CALLER_BUDGET_HEADROOM.compareTo(halfTimeout) <= 0 ? CALLER_BUDGET_HEADROOM : halfTimeout;
        long budgetMillis = requestTimeout.minus(headroom).toMillis();
        return budgetMillis > 0 ? Optional.of(Long.toString(budgetMillis)) : Optional.empty();
    }

    /**
     * Formats {@value #FIRST_BYTE_BUDGET_HEADER} in decimal seconds from a positive millisecond budget.
     *
     * @param budgetMillis positive first-byte deadline in milliseconds
     * @return decimal seconds string, or empty when non-positive
     */
    public static Optional<String> firstByteBudgetSeconds(long budgetMillis) {
        if (budgetMillis <= 0) {
            return Optional.empty();
        }
        return Optional.of(BigDecimal.valueOf(budgetMillis, MILLISECONDS_PER_SECOND_SCALE)
            .stripTrailingZeros()
            .toPlainString());
    }

    /**
     * Reports whether response headers explicitly instruct callers not to retry ({@code x-should-retry: false}).
     *
     * @param responseHeaders HTTP headers returned by the gateway or upstream SDK
     * @return true when retry is explicitly forbidden
     */
    public static boolean forbidsRetry(Headers responseHeaders) {
        if (responseHeaders == null) {
            return false;
        }
        for (String headerValue : responseHeaders.values(SHOULD_RETRY_HEADER)) {
            if (headerValue != null && "false".equalsIgnoreCase(headerValue.trim())) {
                return true;
            }
        }
        return false;
    }
}
