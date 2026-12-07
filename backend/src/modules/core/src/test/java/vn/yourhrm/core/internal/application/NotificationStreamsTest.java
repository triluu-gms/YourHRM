package vn.yourhrm.core.internal.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import java.io.IOException;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionSynchronizationUtils;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/** FE-BUG-002: a dead SSE stream must never turn a committed workflow action into an HTTP 500. */
class NotificationStreamsTest {

    private static final UUID TENANT = UUID.randomUUID();
    private static final UUID USER = UUID.randomUUID();

    @AfterEach
    void clearSynchronisation() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    void pushToACompletedStreamDropsItWithoutThrowing() {
        NotificationStreams streams = new NotificationStreams();
        SseEmitter dead = streams.open(TENANT, USER);
        dead.complete(); // no handler attached: send() now throws IllegalStateException
        assertThat(streams.openStreams(TENANT, USER)).isEqualTo(1);

        assertThatCode(() -> streams.push(TENANT, USER, UUID.randomUUID(), "Hello")).doesNotThrowAnyException();
        assertThat(streams.openStreams(TENANT, USER)).isZero();
    }

    @Test
    void pushSurvivesAStreamWhoseCompletionThrows() {
        NotificationStreams streams = new NotificationStreams();
        // what Tomcat does after an async error: send fails, and completing the emitter fails as well
        SseEmitter broken = new SseEmitter() {
            @Override
            public void send(SseEventBuilder builder) throws IOException {
                throw new IOException("Broken pipe");
            }

            @Override
            public void completeWithError(Throwable ex) {
                throw new IllegalStateException("A non-container (application) thread attempted to use the "
                        + "AsyncContext after an error had occurred");
            }
        };
        streams.register(TENANT, USER, broken);
        SseEmitter healthy = streams.open(TENANT, USER);

        assertThatCode(() -> streams.push(TENANT, USER, UUID.randomUUID(), "Hello")).doesNotThrowAnyException();
        assertThat(streams.openStreams(TENANT, USER)).isEqualTo(1);
        assertThat(healthy).isNotNull();
    }

    @Test
    void afterCommitSideEffectsAreBestEffortAndDoNotSkipOthers() {
        TransactionSynchronizationManager.initSynchronization();
        AtomicBoolean second = new AtomicBoolean();
        NotificationService.afterCommit(() -> {
            throw new IllegalStateException("push failed");
        });
        NotificationService.afterCommit(() -> second.set(true));
        List<TransactionSynchronization> registered = TransactionSynchronizationManager.getSynchronizations();

        assertThatCode(() -> TransactionSynchronizationUtils.invokeAfterCommit(registered))
                .doesNotThrowAnyException();
        assertThat(second).isTrue();
    }

    @Test
    void afterCommitWithoutTransactionRunsNowAndSwallowsTheFailure() {
        assertThatCode(() -> NotificationService.afterCommit(() -> {
            throw new IllegalStateException("push failed");
        })).doesNotThrowAnyException();
    }
}
