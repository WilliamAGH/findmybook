package net.findmybook.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.io.IOException;
import java.util.UUID;
import java.util.concurrent.ScheduledExecutorService;
import net.findmybook.support.ai.BookAiContentRequestQueue;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

class BookAiContentSseOrchestratorTest {

    @Test
    @DisplayName("terminal error delivery failure logs the request id and book id")
    void should_LogRequestAndBookIdentity_When_TerminalErrorDeliveryFails() {
        BookAiContentSseOrchestrator orchestrator = new BookAiContentSseOrchestrator(
            mock(BookAiContentRequestQueue.class), mock(ScheduledExecutorService.class));
        UUID bookId = UUID.randomUUID();
        Logger logger = (Logger) LoggerFactory.getLogger(BookAiContentSseOrchestrator.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            orchestrator.emitTerminalError(
                new DisconnectedEmitter(),
                BookAiContentSseOrchestrator.StreamIdentity.queued("request-42", bookId),
                AiErrorCode.GENERATION_FAILED,
                "failed");

            assertThat(appender.list)
                .extracting(ILoggingEvent::getFormattedMessage)
                .anySatisfy(message -> assertThat(message)
                    .contains("AI error event delivery failed")
                    .contains("requestId=request-42")
                    .contains("bookId=" + bookId));
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }
    }

    private static final class DisconnectedEmitter extends SseEmitter {
        @Override
        public void send(SseEventBuilder builder) throws IOException {
            throw new IOException("client disconnected");
        }
    }
}
