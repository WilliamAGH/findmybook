package net.findmybook.util;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.PatternLayout;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.LoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import net.findmybook.mapper.GoogleBooksMapper;
import net.findmybook.service.GoogleApiFetcher;
import net.findmybook.service.NewYorkTimesService;
import net.findmybook.support.search.GoogleExternalSearchFlow;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;
import org.springframework.web.reactive.function.client.ClientRequest;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.time.LocalDate;
import java.net.URI;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.*;

public class ExternalApiLoggerTest {

    @Test
    void should_LogOnlyAuthenticatedBlock_When_CircuitIsOpen() {
        LoggerContext context = new LoggerContext();
        ch.qos.logback.classic.Logger logger = context.getLogger("circuit-block-test");
        ListAppender<ILoggingEvent> events = new ListAppender<>();
        events.start();
        logger.addAppender(events);
        try {
            ExternalApiLogger.logCircuitBreakerBlocked(logger, "GoogleBooks", "books?key=secret");

            assertEquals(1, events.list.size());
            assertEquals(Level.INFO, events.list.getFirst().getLevel());
            assertEquals(
                "external_api event=circuit_breaker_open api=GoogleBooks auth=authenticated query='books?key=********'",
                events.list.getFirst().getFormattedMessage());
        } finally {
            logger.detachAppender(events);
            events.stop();
            context.stop();
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void should_LogFallbackDecision_When_AuthenticatedSearchFails(boolean fallbackAllowed) {
        GoogleApiFetcher fetcher = mock(GoogleApiFetcher.class);
        GoogleBooksMapper mapper = mock(GoogleBooksMapper.class);
        when(fetcher.isApiKeyAvailable()).thenReturn(true);
        when(fetcher.isGoogleFallbackEnabled()).thenReturn(true);
        when(fetcher.isFallbackAllowed()).thenReturn(fallbackAllowed);
        when(fetcher.streamSearchItems("books", 1, "relevance", null, true))
            .thenReturn(Flux.error(new IllegalStateException("authenticated circuit open")));
        if (fallbackAllowed) {
            when(fetcher.streamSearchItems("books", 1, "relevance", null, false)).thenReturn(Flux.empty());
        }
        GoogleExternalSearchFlow flow = new GoogleExternalSearchFlow(Optional.of(fetcher), Optional.of(mapper));
        ch.qos.logback.classic.Logger logger =
            (ch.qos.logback.classic.Logger) LoggerFactory.getLogger(GoogleExternalSearchFlow.class);
        ListAppender<ILoggingEvent> events = new ListAppender<>();
        events.start();
        logger.addAppender(events);
        try {
            var results = flow.streamCandidates("books", "relevance", null, 1);
            assertTrue(events.list.isEmpty());
            if (fallbackAllowed) {
                StepVerifier.create(results).verifyComplete();
            } else {
                StepVerifier.create(results).expectError(IllegalStateException.class).verify();
            }

            assertEquals(1, events.list.size());
            assertEquals(Level.INFO, events.list.getFirst().getLevel());
            assertEquals(fallbackAllowed
                    ? "Attempting Google Books unauthenticated fallback search"
                    : "Google Books unauthenticated fallback skipped: fallback circuit is open",
                events.list.getFirst().getFormattedMessage());
        } finally {
            logger.detachAppender(events);
            events.stop();
        }
    }

    @Test
    public void testLogHttpRequestMasksApiKey() {
        List<ILoggingEvent> events = captureEvents(logger ->
            ExternalApiLogger.logHttpRequest(
                logger,
                "GET",
                "https://www.googleapis.com/books/v1/volumes?q=Java&key=AIzaSyA_SECRET_KEY",
                true
            )
        );

        assertEquals(1, events.size());
        assertEquals(Level.INFO, events.getFirst().getLevel());
        String logMessage = events.getFirst().getFormattedMessage();
        assertFalse(logMessage.contains("AIzaSyA_SECRET_KEY"), "Log message should not contain the actual API key");
        assertTrue(logMessage.contains("key=********"), "Log message should contain masked API key");
    }

    @Test
    public void testLogHttpResponseMasksApiKey() {
        List<ILoggingEvent> events = captureEvents(logger ->
            ExternalApiLogger.logHttpResponse(
                logger,
                200,
                "https://www.googleapis.com/books/v1/volumes?q=Java&key=AIzaSyA_SECRET_KEY",
                1024
            )
        );

        assertEquals(1, events.size());
        assertEquals(Level.INFO, events.getFirst().getLevel());
        String logMessage = events.getFirst().getFormattedMessage();
        assertFalse(logMessage.contains("AIzaSyA_SECRET_KEY"), "Log message should not contain the actual API key");
        assertTrue(logMessage.contains("key=********"), "Log message should contain masked API key");
    }

    @Test
    public void testLogApiCallFailureMasksApiKey() {
        String reason = "TOKEN=failure-secret diagnostics:API_Key=colon-secret api-key=space-secret status=503";

        List<ILoggingEvent> events = captureEvents(logger ->
            ExternalApiLogger.logApiCallFailure(logger, "GoogleBooks", "FETCH_VOLUME", "volume lookup", reason)
        );

        assertEquals(1, events.size());
        assertEquals(Level.WARN, events.getFirst().getLevel());
        String logMessage = events.getFirst().getFormattedMessage();
        assertFalse(logMessage.contains("failure-secret"), "Log message should redact an assignment at fragment start");
        assertFalse(logMessage.contains("colon-secret"), "Log message should redact an assignment after a colon");
        assertFalse(logMessage.contains("space-secret"), "Log message should redact an assignment after whitespace");
        assertTrue(logMessage.contains("TOKEN=********"), "Log message should preserve the rendered credential key");
        assertTrue(logMessage.contains("diagnostics:API_Key=********"), "Log message should preserve diagnostic labels");
        assertTrue(logMessage.contains("api-key=********"), "Log message should preserve whitespace-separated fields");
        assertTrue(logMessage.contains("status=503"), "Log message should preserve nonsecret diagnostics");
    }

    @Test
    public void testSanitizeHandlesMultipleParametersAndPositions() {
        List<String> messages = captureEvents(logger -> {
            // key at the end
            ExternalApiLogger.logHttpRequest(logger, "GET", "https://api.example.com/data?q=test&key=secret123", true);
            // api_key at the beginning
            ExternalApiLogger.logHttpRequest(logger, "GET", "https://api.example.com/data?api_key=secret456&q=test", true);
            // token in the middle
            ExternalApiLogger.logHttpRequest(logger, "GET", "https://api.example.com/data?a=1&token=secret789&b=2", true);
            // multiple sensitive params
            ExternalApiLogger.logHttpRequest(logger, "GET", "https://api.example.com/data?key=s1&token=s2", true);
            // NYT uses a hyphenated query parameter name
            ExternalApiLogger.logHttpRequest(logger, "GET", "https://api.nytimes.com/svc/books/v3/lists/overview.json?api-key=nyt-secret", true);
        }).stream().map(ILoggingEvent::getFormattedMessage).toList();

        assertEquals(5, messages.size());

        assertTrue(messages.get(0).contains("key=********"), "Should mask key at the end");
        assertFalse(messages.get(0).contains("secret123"));

        assertTrue(messages.get(1).contains("api_key=********"), "Should mask api_key at the beginning");
        assertFalse(messages.get(1).contains("secret456"));

        assertTrue(messages.get(2).contains("token=********"), "Should mask token in the middle");
        assertFalse(messages.get(2).contains("secret789"));
        assertTrue(messages.get(2).contains("&b=2"), "Should preserve subsequent parameters");

        assertTrue(messages.get(3).contains("key=********"), "Should mask multiple params (key)");
        assertTrue(messages.get(3).contains("token=********"), "Should mask multiple params (token)");
        assertFalse(messages.get(3).contains("s1"));
        assertFalse(messages.get(3).contains("s2"));

        assertTrue(messages.get(4).contains("api-key=********"), "Should mask api-key");
        assertFalse(messages.get(4).contains("nyt-secret"));
    }

    private static List<ILoggingEvent> captureEvents(java.util.function.Consumer<org.slf4j.Logger> action) {
        LoggerContext context = new LoggerContext();
        ch.qos.logback.classic.Logger logger = context.getLogger("external-api-logger-test");
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            action.accept(logger);
            return List.copyOf(appender.list);
        } finally {
            logger.detachAppender(appender);
            appender.stop();
            context.stop();
        }
    }

    @Test
    void should_PreserveEncodedQueryAndFailureCauseWithoutCredential_When_NytRequestFails() {
        String apiKey = "nyt secret&sentinel";
        AtomicReference<URI> preAuthenticationUri = new AtomicReference<>();
        AtomicReference<URI> outboundUri = new AtomicReference<>();
        WebClient.Builder builder = WebClient.builder()
            .filter((request, next) -> {
                URI encodedQueryUri = URI.create(request.url().toASCIIString() + "&list=hardcover%20fiction");
                preAuthenticationUri.set(encodedQueryUri);
                ClientRequest encodedQueryRequest = ClientRequest.from(request)
                    .url(encodedQueryUri)
                    .build();
                return next.exchange(encodedQueryRequest);
            })
            .exchangeFunction(request -> {
                outboundUri.set(request.url());
                return Mono.error(new IllegalStateException("network failure"));
            });
        NewYorkTimesService service = new NewYorkTimesService(
            builder,
            "https://api.nytimes.com/svc/books/v3",
            apiKey,
            null
        );
        ch.qos.logback.classic.Logger serviceLogger =
            (ch.qos.logback.classic.Logger) LoggerFactory.getLogger(NewYorkTimesService.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        serviceLogger.addAppender(appender);

        try {
            StepVerifier.create(service.fetchBestsellerListOverview(LocalDate.of(2026, 8, 2)))
                .expectErrorSatisfies(error -> {
                    assertTrue(error instanceof IllegalStateException);
                    assertTrue(error.getMessage().contains("IllegalStateException"));
                    assertFalse(error.getMessage().contains(apiKey));
                    assertTrue(error.getCause() instanceof IllegalStateException);
                    String diagnostic = error.getCause().toString()
                        + List.of(error.getCause().getSuppressed());
                    assertFalse(diagnostic.contains(apiKey));
                    assertTrue(diagnostic.contains("Request to GET https://api.nytimes.com"));
                })
                .verify();

            assertFalse(preAuthenticationUri.get().getRawQuery().contains("api-key="));
            String outboundQuery = outboundUri.get().getRawQuery();
            assertTrue(outboundQuery.contains("published_date=2026-08-02"));
            assertTrue(outboundQuery.contains("list=hardcover%20fiction"));
            assertFalse(outboundQuery.contains("%2520"));
            assertTrue(outboundQuery.contains("api-key=nyt%20secret%26sentinel"));
            assertTrue(appender.list.stream()
                .map(ILoggingEvent::getFormattedMessage)
                .noneMatch(message -> message.contains(apiKey)));
        } finally {
            serviceLogger.detachAppender(appender);
            appender.stop();
        }
    }

    @Test
    void should_RedactCredentialFromCompleteRenderedEvent_When_ThrowableContainsRequestUrl() {
        String apiKey = "nyt-rendered-secret-sentinel";
        LoggerContext context = new LoggerContext();
        PatternLayout layout = new PatternLayout();
        layout.setContext(context);
        layout.getInstanceConverterMap().put(
            "maskSensitiveQueryParameters",
            ExternalApiLogger.SensitiveQueryParameterConverter::new
        );
        layout.setPattern("%maskSensitiveQueryParameters(%msg%n%ex)");
        layout.start();
        try {
            IllegalStateException requestFailure = new IllegalStateException(
                "credentials:API-KEY=" + apiKey + " published_date=2026-08-02"
            );
            LoggingEvent event = new LoggingEvent(
                ExternalApiLoggerTest.class.getName(),
                context.getLogger("credential-redaction-test"),
                Level.ERROR,
                "ToKeN=rendered-message-secret NYT refresh failed",
                requestFailure,
                null
            );

            String renderedEvent = layout.doLayout(event);

            assertFalse(renderedEvent.contains(apiKey));
            assertFalse(renderedEvent.contains("rendered-message-secret"));
            assertTrue(renderedEvent.contains("API-KEY=********"));
            assertTrue(renderedEvent.contains("ToKeN=********"));
            assertTrue(renderedEvent.contains("published_date=2026-08-02"));
            assertTrue(renderedEvent.contains("IllegalStateException"));
            assertTrue(renderedEvent.contains("NYT refresh failed"));
        } finally {
            layout.stop();
            context.stop();
        }
    }

    @Test
    void should_RedactSignedUrlCredentials_When_CompleteEventIsRendered() {
        String renderedEvent = renderCompleteEvent(
            "AWS signed URL https://covers.example/object?AWSAccessKeyId=aws-access-secret"
                + "&X-Amz-Credential=aws-credential-secret"
                + "&X-Amz-Signature=aws-signature-secret"
                + "&X-Amz-Security-Token=aws-token-secret "
                + "Google signed URL https://storage.example/object?GoogleAccessId=google-access-secret"
                + "&Signature=google-signature-secret"
                + "&X-Goog-Credential=google-credential-secret"
                + "&X-Goog-Signature=google-x-signature-secret"
                + "&X-Goog-Security-Token=google-token-secret "
                + "access_token=oauth-secret client_secret=client-secret "
                + "wrapped(api-key='quoted-secret')",
            null
        );

        assertFalse(renderedEvent.contains("aws-access-secret"));
        assertFalse(renderedEvent.contains("aws-credential-secret"));
        assertFalse(renderedEvent.contains("aws-signature-secret"));
        assertFalse(renderedEvent.contains("aws-token-secret"));
        assertFalse(renderedEvent.contains("google-access-secret"));
        assertFalse(renderedEvent.contains("google-signature-secret"));
        assertFalse(renderedEvent.contains("google-credential-secret"));
        assertFalse(renderedEvent.contains("google-x-signature-secret"));
        assertFalse(renderedEvent.contains("google-token-secret"));
        assertFalse(renderedEvent.contains("oauth-secret"));
        assertFalse(renderedEvent.contains("client-secret"));
        assertFalse(renderedEvent.contains("quoted-secret"));
        assertTrue(renderedEvent.contains("AWSAccessKeyId=********"));
        assertTrue(renderedEvent.contains("X-Amz-Credential=********"));
        assertTrue(renderedEvent.contains("X-Amz-Signature=********"));
        assertTrue(renderedEvent.contains("X-Amz-Security-Token=********"));
        assertTrue(renderedEvent.contains("GoogleAccessId=********"));
        assertTrue(renderedEvent.contains("Signature=********"));
        assertTrue(renderedEvent.contains("X-Goog-Credential=********"));
        assertTrue(renderedEvent.contains("X-Goog-Signature=********"));
        assertTrue(renderedEvent.contains("X-Goog-Security-Token=********"));
        assertTrue(renderedEvent.contains("access_token=********"));
        assertTrue(renderedEvent.contains("client_secret=********"));
        assertTrue(renderedEvent.contains("wrapped(api-key='********')"));
    }

    @Test
    void should_PreserveDomainObjectKey_When_BareKeyIsNotAQueryParameter() {
        String renderedEvent = renderCompleteEvent(
            "S3 cover lookup failed bucket=covers key=images/books/9780316769488.jpg correlation=cover-refresh",
            null
        );

        assertTrue(renderedEvent.contains("key=images/books/9780316769488.jpg"));
        assertTrue(renderedEvent.contains("correlation=cover-refresh"));
    }

    @Test
    void should_RedactCompleteCredential_When_QueryValueContainsUriSubDelimiters() {
        String renderedEvent = renderCompleteEvent(
            "https://api.example/data?api-key=prefix,suffix;tail)end&query=books",
            null
        );

        assertFalse(renderedEvent.contains("prefix"));
        assertFalse(renderedEvent.contains("suffix"));
        assertFalse(renderedEvent.contains("tail"));
        assertFalse(renderedEvent.contains(")end"));
        assertTrue(renderedEvent.contains("api-key=********&query=books"));
    }

    private static String renderCompleteEvent(String message, Throwable throwable) {
        LoggerContext context = new LoggerContext();
        PatternLayout layout = new PatternLayout();
        layout.setContext(context);
        layout.getInstanceConverterMap().put(
            "maskSensitiveQueryParameters",
            ExternalApiLogger.SensitiveQueryParameterConverter::new
        );
        layout.setPattern("%maskSensitiveQueryParameters(%msg%n%ex)");
        layout.start();
        try {
            LoggingEvent event = new LoggingEvent(
                ExternalApiLoggerTest.class.getName(),
                context.getLogger("credential-redaction-test"),
                Level.ERROR,
                message,
                throwable,
                null
            );
            return layout.doLayout(event);
        } finally {
            layout.stop();
            context.stop();
        }
    }
}
