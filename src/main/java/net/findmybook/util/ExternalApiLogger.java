package net.findmybook.util;

import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.pattern.CompositeConverter;
import org.slf4j.Logger;

import java.util.regex.Pattern;

/**
 * Centralized console logging for external API calls during opportunistic backfill/supplementation.
 *
 * These logs help debug the tiered search flow:
 * - Postgres (primary)
 * - Google Books authenticated (supplement)
 * - Google Books unauthenticated (fallback supplement)
 * - OpenLibrary (final fallback)
 */
public class ExternalApiLogger {

    private static final String REDACTED_CREDENTIAL = "********";
    private static final String NAMED_CREDENTIAL_PARAMETER_NAMES =
        "api[-_]key|token|access_token|signature|x-amz-signature|x-amz-credential|"
            + "x-amz-security-token|x-goog-signature|x-goog-credential|x-goog-security-token|"
            + "awsaccesskeyid|googleaccessid|client_secret";
    private static final Pattern QUERY_CREDENTIAL_ASSIGNMENT = Pattern.compile(
        "([?&](?:key|" + NAMED_CREDENTIAL_PARAMETER_NAMES + ")\\s*=\\s*)[^&#\\s]*",
        Pattern.CASE_INSENSITIVE
    );
    private static final Pattern QUOTED_CREDENTIAL_ASSIGNMENT = Pattern.compile(
        "(?<![?&A-Za-z0-9_-])((?:" + NAMED_CREDENTIAL_PARAMETER_NAMES
            + ")\\s*=\\s*)(['\"])[^'\"\\r\\n]*\\2",
        Pattern.CASE_INSENSITIVE
    );
    private static final Pattern CREDENTIAL_ASSIGNMENT = Pattern.compile(
        "(?<![?&A-Za-z0-9_-])((?:" + NAMED_CREDENTIAL_PARAMETER_NAMES
            + ")\\s*=\\s*)(?!['\"])[^\\s]*",
        Pattern.CASE_INSENSITIVE
    );

    /**
     * Masks credentials while preserving non-query domain fields such as S3 object {@code key=} values.
     */
    private static String sanitize(String input) {
        if (input == null) {
            return null;
        }
        String withoutQueryCredentials = QUERY_CREDENTIAL_ASSIGNMENT.matcher(input)
            .replaceAll("$1" + REDACTED_CREDENTIAL);
        String withoutQuotedCredentials = QUOTED_CREDENTIAL_ASSIGNMENT.matcher(withoutQueryCredentials)
            .replaceAll("$1$2" + REDACTED_CREDENTIAL + "$2");
        return CREDENTIAL_ASSIGNMENT.matcher(withoutQuotedCredentials)
            .replaceAll("$1" + REDACTED_CREDENTIAL);
    }

    /**
     * Redacts credential query parameters from the complete rendered Logback event.
     *
     * <p>Applying the canonical sanitizer after message and throwable rendering also
     * protects framework-generated diagnostics, including Reactor checkpoints that
     * bypass the explicit external-API logging methods in this class.</p>
     */
    public static final class SensitiveQueryParameterConverter extends CompositeConverter<ILoggingEvent> {

        @Override
        protected String transform(ILoggingEvent event, String renderedEvent) {
            return sanitize(renderedEvent);
        }
    }

    /**
     * Logs an external API call attempt with credentials sanitized.
     */
    public static void logApiCallAttempt(Logger log, String apiName, String operation, String query, boolean authenticated) {
        String authType = authenticated ? "authenticated" : "unauthenticated";
        log.info(
            "external_api event=attempt api={} operation={} auth={} query='{}'",
            apiName,
            operation,
            authType,
            sanitize(query)
        );
    }

    /**
     * Logs an external API call success with result count and sanitized query.
     */
    public static void logApiCallSuccess(Logger log, String apiName, String operation, String query, int resultCount) {
        log.info(
            "external_api event=success api={} operation={} result_count={} query='{}'",
            apiName,
            operation,
            resultCount,
            sanitize(query)
        );
    }

    /**
     * Logs an external API call failure with sanitized query and reason.
     */
    public static void logApiCallFailure(Logger log, String apiName, String operation, String query, String reason) {
        log.warn(
            "external_api event=failure api={} operation={} query='{}' reason='{}'",
            apiName,
            operation,
            sanitize(query),
            sanitize(reason)
        );
    }

    /**
     * Logs when an open circuit breaker blocks an authenticated API call.
     */
    public static void logCircuitBreakerBlocked(Logger log, String apiName, String query) {
        log.info(
            "external_api event=circuit_breaker_open api={} auth=authenticated query='{}'",
            apiName,
            sanitize(query)
        );
    }

    /**
     * Logs when external API fallback is disabled.
     */
    public static void logFallbackDisabled(Logger log, String apiName, String query) {
        log.debug(
            "external_api event=fallback_disabled api={} query='{}'",
            apiName,
            sanitize(query)
        );
    }

    /**
     * Logs the start of a tiered search operation.
     */
    public static void logTieredSearchStart(Logger log,
                                            String query,
                                            int postgresResults,
                                            int desiredTotal,
                                            int externalNeeded) {
        log.info(
            "external_api event=tiered_search_start query='{}' postgres_results={} desired_total={} external_needed={}",
            sanitize(query),
            postgresResults,
            desiredTotal,
            externalNeeded
        );
    }

    /**
     * Logs the completion of a tiered search operation.
     */
    public static void logTieredSearchComplete(Logger log, String query, int postgresResults, int externalResults, int totalResults) {
        log.info(
            "external_api event=tiered_search_complete query='{}' postgres_results={} external_results={} total_results={}",
            sanitize(query),
            postgresResults,
            externalResults,
            totalResults
        );
    }

    /**
     * Logs outbound HTTP request details with credentials sanitized.
     */
    public static void logHttpRequest(Logger log, String method, String url, boolean authenticated) {
        String authType = authenticated ? "authenticated" : "unauthenticated";
        log.info(
            "external_api event=http_request auth={} method={} url={}",
            authType,
            method,
            sanitize(url)
        );
    }

    /**
     * Logs outbound HTTP response details with credentials sanitized.
     */
    public static void logHttpResponse(Logger log, int statusCode, String url, int bodySize) {
        log.info(
            "external_api event=http_response status={} url={} body_bytes={}",
            statusCode,
            sanitize(url),
            bodySize
        );
    }

    /**
     * Logs stream processing progress.
     */
    public static void logStreamProgress(Logger log, String operation, int currentCount, int targetCount) {
        log.debug(
            "external_api event=stream_progress operation={} processed={} target={}",
            operation,
            currentCount,
            targetCount
        );
    }

    /**
     * Logs start of a background hydration attempt for a specific context.
     */
    public static void logHydrationStart(Logger log, String context, String identifier, String correlationId) {
        if (correlationId != null && !correlationId.isBlank()) {
            log.info(
                "external_api event=hydration_start context={} identifier='{}' correlation='{}'",
                context,
                sanitize(identifier),
                sanitize(correlationId)
            );
            return;
        }
        log.info(
            "external_api event=hydration_start context={} identifier='{}'",
            context,
            sanitize(identifier)
        );
    }

    /**
     * Logs success of a hydration attempt, including the canonical identifier that was materialized.
     */
    public static void logHydrationSuccess(Logger log, String context, String identifier, String canonicalId, String tier) {
        if (tier != null && !tier.isBlank()) {
            log.info(
                "external_api event=hydration_success context={} identifier='{}' canonical_id='{}' tier='{}'",
                context,
                sanitize(identifier),
                canonicalId,
                tier
            );
            return;
        }
        log.info(
            "external_api event=hydration_success context={} identifier='{}' canonical_id='{}'",
            context,
            sanitize(identifier),
            canonicalId
        );
    }

    /**
     * Logs failure of a hydration attempt.
     */
    public static void logHydrationFailure(Logger log, String context, String identifier, String reason) {
        log.warn(
            "external_api event=hydration_failure context={} identifier='{}' reason='{}'",
            context,
            sanitize(identifier),
            sanitize(reason)
        );
    }

    /**
     * Logs persistence upsert success for a canonical book record.
     */
    public static void logPersistenceSuccess(Logger log, String context, String canonicalId, boolean created, String title) {
        log.info(
            "external_api event=persistence_upserted context={} state={} canonical_id='{}' title='{}'",
            context,
            created ? "created" : "updated",
            canonicalId,
            title != null ? title : ""
        );
    }

    /**
     * Logs persistence failure for a canonical book record.
     */
    public static void logPersistenceFailure(Logger log, String context, String identifier, String reason) {
        log.warn(
            "external_api event=persistence_failure context={} identifier='{}' reason='{}'",
            context,
            sanitize(identifier),
            sanitize(reason)
        );
    }

}
