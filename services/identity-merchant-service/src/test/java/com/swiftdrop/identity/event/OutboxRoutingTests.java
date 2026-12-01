package com.swiftdrop.identity.event;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.ReturnedMessage;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;
import com.swiftdrop.identity.config.IdentityProperties;

class OutboxRoutingTests {
    private final OutboxEventRepository repository = mock(OutboxEventRepository.class);
    private final RabbitTemplate rabbit = mock(RabbitTemplate.class);
    private final TransactionTemplate transaction = mock(TransactionTemplate.class);
    private final Instant now = Instant.parse("2026-12-01T00:00:00Z");
    private final OutboxEvent event = new OutboxEvent(UUID.randomUUID(), "user.registered", "{}", now);
    private OutboxPublisher publisher;

    @BeforeEach
    void setup() {
        IdentityProperties properties = mock(IdentityProperties.class);
        IdentityProperties.Outbox settings = mock(IdentityProperties.Outbox.class);
        when(properties.outbox()).thenReturn(settings);
        when(settings.batchSize()).thenReturn(50);
        when(repository.lockOldestUnpublished(50)).thenReturn(List.of(event));
        when(transaction.execute(any())).thenAnswer(invocation -> {
            TransactionCallback<?> callback = invocation.getArgument(0);
            return callback.doInTransaction(mock(TransactionStatus.class));
        });
        publisher = new OutboxPublisher(repository, rabbit, transaction,
                Clock.fixed(now, ZoneOffset.UTC), properties);
    }

    private void reply(boolean ack, boolean returned) {
        doAnswer(invocation -> {
            Message message = invocation.getArgument(2);
            CorrelationData correlation = invocation.getArgument(3);
            assertThat(message.getMessageProperties().getMessageId()).isEqualTo(event.getId().toString());
            assertThat(correlation.getId()).isEqualTo(event.getId().toString());
            if (returned) {
                correlation.setReturned(new ReturnedMessage(message, 312, "NO_ROUTE",
                        OutboxPublisher.EXCHANGE, event.getEventType()));
            }
            correlation.getFuture().complete(new CorrelationData.Confirm(ack, ack ? null : "rejected"));
            return null;
        }).when(rabbit).send(eq(OutboxPublisher.EXCHANGE), eq(event.getEventType()),
                any(Message.class), any(CorrelationData.class));
    }

    @Test
    void routedAcknowledgementMarksEventPublished() {
        reply(true, false);
        assertThat(publisher.publishPending().published()).isEqualTo(1);
        assertThat(event.getPublishedAt()).isEqualTo(now);
    }

    @Test
    void returnedAcknowledgementRetainsEventAndRetriesWithSameId() {
        reply(true, true);
        OutboxPublisher.Result failed = publisher.publishPending();
        assertThat(failed.failed()).isTrue();
        assertThat(failed.published()).isZero();
        assertThat(event.getPublishedAt()).isNull();
        reply(true, false);
        assertThat(publisher.publishPending().published()).isEqualTo(1);
        assertThat(event.getPublishedAt()).isEqualTo(now);
    }

    @Test
    void negativeAcknowledgementRetainsEvent() {
        reply(false, false);
        assertThat(publisher.publishPending().failed()).isTrue();
        assertThat(event.getPublishedAt()).isNull();
    }

    @Test
    void failedConfirmationRetainsEvent() {
        doAnswer(invocation -> {
            CorrelationData correlation = invocation.getArgument(3);
            correlation.getFuture().completeExceptionally(new IllegalStateException("connection lost"));
            return null;
        }).when(rabbit).send(anyString(), anyString(), any(Message.class), any(CorrelationData.class));
        assertThat(publisher.publishPending().failed()).isTrue();
        assertThat(event.getPublishedAt()).isNull();
    }
}
