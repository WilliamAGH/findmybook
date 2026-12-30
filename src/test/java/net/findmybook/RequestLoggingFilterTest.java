package net.findmybook;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import jakarta.servlet.ServletException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.io.IOException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RequestLoggingFilterTest {

    private RequestLoggingFilter filter;
    private Logger filterLogger;
    private Level previousLevel;
    private ListAppender<ILoggingEvent> appender;

    @BeforeEach
    void setUp() {
        filter = new RequestLoggingFilter();
        filterLogger = (Logger) LoggerFactory.getLogger(RequestLoggingFilter.class);
        previousLevel = filterLogger.getLevel();
        filterLogger.setLevel(Level.DEBUG);
        appender = new ListAppender<>();
        appender.start();
        filterLogger.addAppender(appender);
    }

    @AfterEach
    void tearDown() {
        MDC.clear();
        filterLogger.detachAppender(appender);
        appender.stop();
        filterLogger.setLevel(previousLevel);
    }

    @Test
    void should_EmitSingleDebugCompletionLineWithTraceFields_When_RequestReturnsOk()
            throws ServletException, IOException {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/books/search");
        MockHttpServletResponse response = new MockHttpServletResponse();
        response.setStatus(200);
        MDC.put("traceId", "4bf92f3577b34da6a3ce929d0e0e4736");
        MDC.put("spanId", "00f067aa0ba902b7");

        filter.doFilter(request, response, new MockFilterChain());

        assertEquals(1, appender.list.size());
        ILoggingEvent event = appender.list.getFirst();
        assertEquals(Level.DEBUG, event.getLevel());
        String message = event.getFormattedMessage();
        assertTrue(message.contains("method=GET"));
        assertTrue(message.contains("path=/api/books/search"));
        assertTrue(message.contains("status=200"));
        assertTrue(message.contains("duration_ms="));
        assertTrue(message.contains("trace_id=4bf92f3577b34da6a3ce929d0e0e4736"));
        assertTrue(message.contains("span_id=00f067aa0ba902b7"));
    }

    @Test
    void should_EmitSingleInfoLineWithDashTraceFields_When_ClientErrorWithoutMdc()
            throws ServletException, IOException {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/books/missing");
        MockHttpServletResponse response = new MockHttpServletResponse();
        response.setStatus(404);

        filter.doFilter(request, response, new MockFilterChain());

        assertEquals(1, appender.list.size());
        ILoggingEvent event = appender.list.getFirst();
        assertEquals(Level.INFO, event.getLevel());
        String message = event.getFormattedMessage();
        assertTrue(message.contains("status=404"));
        assertTrue(message.contains("trace_id=-"));
        assertTrue(message.contains("span_id=-"));
    }

    @Test
    void should_EmitSingleErrorLine_When_FilterChainThrowsException() {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/books");
        MockHttpServletResponse response = new MockHttpServletResponse();
        MDC.put("traceId", "trace-err");
        MDC.put("spanId", "span-err");

        assertThrows(IllegalStateException.class, () ->
            filter.doFilter(request, response, (req, res) -> {
                throw new IllegalStateException("boom");
            })
        );

        assertEquals(1, appender.list.size());
        ILoggingEvent event = appender.list.getFirst();
        assertEquals(Level.ERROR, event.getLevel());
        String message = event.getFormattedMessage();
        assertTrue(message.contains("method=POST"));
        assertTrue(message.contains("path=/api/books"));
        assertTrue(message.contains("status=500"));
        assertTrue(message.contains("duration_ms="));
        assertTrue(message.contains("trace_id=trace-err"));
        assertTrue(message.contains("span_id=span-err"));
        assertTrue(message.contains("exception_type=IllegalStateException"));
    }

    @Test
    void should_SkipLogging_When_RequestIsStaticAsset() throws ServletException, IOException {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/frontend/app.js");
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, new MockFilterChain());

        assertTrue(appender.list.isEmpty());
    }
}
