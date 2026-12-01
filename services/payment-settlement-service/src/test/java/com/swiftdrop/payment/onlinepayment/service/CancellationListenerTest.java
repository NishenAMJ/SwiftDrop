package com.swiftdrop.payment.onlinepayment.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;

import com.swiftdrop.payment.config.TransientRetryDelay;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.dao.DataAccessResourceFailureException;

/** Dead-letter for bad events, pause-then-requeue for outages. */
class CancellationListenerTest {

    private static final class CountingDelay extends TransientRetryDelay {
        int pauses;
        CountingDelay() { super(0); }
        @Override public void pause() { pauses++; }
    }

    private final CancellationService service = mock(CancellationService.class);
    private final CountingDelay delay = new CountingDelay();
    private final CancellationListener listener = new CancellationListener(service, delay);
    private final Message message = new Message("{}".getBytes(StandardCharsets.UTF_8), new MessageProperties());

    @Test
    void acceptedEventsAreAcknowledged() {
        assertThatCode(() -> listener.receive(message)).doesNotThrowAnyException();
        assertThat(delay.pauses).isZero();
    }

    @Test
    void invalidOrConflictingEventsAreDeadLetteredImmediately() {
        doThrow(new IllegalArgumentException("Conflicting cancellation replay")).when(service).accept(anyString());

        assertThatThrownBy(() -> listener.receive(message)).isInstanceOf(AmqpRejectAndDontRequeueException.class);
        assertThat(delay.pauses).isZero();
    }

    @Test
    void databaseOutagesPauseThenPropagateSoTheMessageIsRequeued() {
        doThrow(new DataAccessResourceFailureException("db down")).when(service).accept(anyString());

        assertThatThrownBy(() -> listener.receive(message)).isInstanceOf(DataAccessResourceFailureException.class);
        assertThat(delay.pauses).isEqualTo(1);
    }
}
