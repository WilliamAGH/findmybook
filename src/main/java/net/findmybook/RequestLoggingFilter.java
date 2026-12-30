/**
 * Request logging and timing filter for HTTP requests.
 *
 * <p>Emits one completion record per non-static request with method, path, status,
 * duration, and active trace MDC identifiers.
 */
package net.findmybook;

import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.TimeUnit;

@Component
public class RequestLoggingFilter implements Filter {
    private static final Logger logger = LoggerFactory.getLogger(RequestLoggingFilter.class);
    private static final Set<String> STATIC_RESOURCE_EXTENSIONS = Set.of(
        "png", "jpg", "jpeg", "svg", "css", "js", "ico", "html"
    );
    private static final int HTTP_CLIENT_ERROR_MIN = 400;
    private static final int HTTP_SERVER_ERROR_MIN = 500;
    private static final int HTTP_INTERNAL_SERVER_ERROR = 500;
    private static final String MDC_TRACE_ID = "traceId";
    private static final String MDC_SPAN_ID = "spanId";
    private static final String MISSING_TRACE_FIELD = "-";

    /**
     * Processes an HTTP request through the filter chain and logs one completion line.
     *
     * <p>Non-API static asset requests are passed through without logging. Failures emit
     * a single error record with status 500 before rethrowing.
     *
     * @param request the incoming servlet request
     * @param response the servlet response
     * @param chain the filter processing chain
     * @throws IOException if an I/O error occurs during request processing
     * @throws ServletException if a servlet error occurs during processing
     */
    @Override
    public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        HttpServletRequest req = (HttpServletRequest) request;
        String uri = req.getRequestURI();
        String ext = "";
        int dotIdx = uri.lastIndexOf('.');
        if (dotIdx > 0 && dotIdx < uri.length() - 1) {
            ext = uri.substring(dotIdx + 1).toLowerCase(Locale.ROOT);
        }
        boolean isApi = uri.startsWith("/api");
        if (!isApi && STATIC_RESOURCE_EXTENSIONS.contains(ext)) {
            chain.doFilter(request, response);
            return;
        }
        long startNanos = System.nanoTime();
        try {
            chain.doFilter(request, response);
        } catch (IOException | ServletException | RuntimeException requestFailure) {
            long durationMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
            logger.error(
                "http request method={} path={} status={} duration_ms={} trace_id={} span_id={} exception_type={} message={}",
                req.getMethod(),
                uri,
                HTTP_INTERNAL_SERVER_ERROR,
                durationMs,
                mdcValueOrDash(MDC_TRACE_ID),
                mdcValueOrDash(MDC_SPAN_ID),
                requestFailure.getClass().getSimpleName(),
                requestFailure.getMessage()
            );
            throw requestFailure;
        }
        long durationMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
        int status = response instanceof HttpServletResponse httpResponse ? httpResponse.getStatus() : 0;
        String traceId = mdcValueOrDash(MDC_TRACE_ID);
        String spanId = mdcValueOrDash(MDC_SPAN_ID);
        if (status >= HTTP_SERVER_ERROR_MIN) {
            logger.error(
                "http request method={} path={} status={} duration_ms={} trace_id={} span_id={}",
                req.getMethod(), uri, status, durationMs, traceId, spanId
            );
        } else if (status >= HTTP_CLIENT_ERROR_MIN) {
            logger.info(
                "http request method={} path={} status={} duration_ms={} trace_id={} span_id={}",
                req.getMethod(), uri, status, durationMs, traceId, spanId
            );
        } else {
            logger.debug(
                "http request method={} path={} status={} duration_ms={} trace_id={} span_id={}",
                req.getMethod(), uri, status, durationMs, traceId, spanId
            );
        }
    }

    private static String mdcValueOrDash(String key) {
        String value = MDC.get(key);
        return (value == null || value.isBlank()) ? MISSING_TRACE_FIELD : value;
    }
}
