package com.swiftdrop.delivery.courier.events;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * Sends outbox rows to RabbitMQ. A row is marked published only after the broker confirms it, so a
 * crash or outage means a retry (at-least-once); consumers skip duplicates by eventId.
 *
 * <p>Messages are sent as mandatory. A topic exchange silently drops a message no queue is bound to,
 * and the broker still confirms it. For cash-collection events that would lose money records, so a
 * returned COD event is treated as not published and retried until Payment & Settlement has declared
 * its queues. Other returned events are logged and marked published, as before.
 */
@Component
@ConditionalOnProperty(name = "delivery.outbox.enabled", havingValue = "true", matchIfMissing = true)
public class OutboxPublisher {

    private static final Logger LOG = LoggerFactory.getLogger(OutboxPublisher.class);
    private static final int BATCH_SIZE = 20;
    /** Financial events that must reach a queue. */
    static final Set<String> MUST_BE_ROUTED = Set.of("delivery.cod-collected", "customer-cod.collected");

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;
    private final RabbitTemplate rabbit;
    private final String table;

    public OutboxPublisher(JdbcTemplate jdbc, TransactionTemplate transaction, RabbitTemplate rabbit,
                           @Value("${delivery.outbox.table:delivery_operations.outbox_events}") String table) {
        this.jdbc = jdbc;
        this.transaction = transaction;
        this.rabbit = rabbit;
        this.table = table;
        // Returns need spring.rabbitmq.publisher-returns=true as well (application.yaml).
        this.rabbit.setMandatory(true);
    }

    @Scheduled(fixedDelayString = "${delivery.outbox.delay-ms:2000}")
    public void publishPending() {
        // Rows stay locked for the whole batch, so two instances never publish the same row.
        transaction.executeWithoutResult(status -> {
            var due = jdbc.queryForList(
                    "SELECT id, exchange, routing_key, payload, attempts FROM " + table
                            + " WHERE published_at IS NULL AND next_attempt_at <= ?"
                            + " ORDER BY created_at LIMIT " + BATCH_SIZE + " FOR UPDATE SKIP LOCKED",
                    Timestamp.from(Instant.now()));
            for (var row : due) {
                publish(row.get("id"), (String) row.get("exchange"), (String) row.get("routing_key"),
                        (String) row.get("payload"), ((Number) row.get("attempts")).intValue());
            }
        });
    }

    private void publish(Object rawId, String exchange, String routingKey, String payload, int attempts) {
        var id = rawId instanceof UUID uuid ? uuid : UUID.fromString(rawId.toString());
        try {
            var properties = new MessageProperties();
            properties.setContentType(MessageProperties.CONTENT_TYPE_JSON);
            properties.setMessageId(id.toString());
            properties.setDeliveryMode(MessageDeliveryMode.PERSISTENT);
            var correlation = new CorrelationData(id.toString());
            rabbit.send(exchange, routingKey,
                    new Message(payload.getBytes(StandardCharsets.UTF_8), properties), correlation);
            var confirm = correlation.getFuture().get(5, TimeUnit.SECONDS);
            if (!confirm.ack()) {
                throw new IllegalStateException("Broker did not confirm the message");
            }
            if (correlation.getReturned() != null) {
                if (MUST_BE_ROUTED.contains(routingKey)) {
                    throw new IllegalStateException("No queue is bound for " + routingKey
                            + " on " + exchange + "; start Payment & Settlement so it declares its COD queues");
                }
                LOG.info("Delivery event had no bound queue eventId={} routingKey={}", id, routingKey);
            }
            jdbc.update("UPDATE " + table + " SET published_at = ? WHERE id = ?", Timestamp.from(Instant.now()), id);
        } catch (Exception failure) {
            if (failure instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            var next = attempts + 1;
            var delaySeconds = Math.min(300L, 1L << Math.min(next, 8));
            jdbc.update("UPDATE " + table + " SET attempts = ?, next_attempt_at = ? WHERE id = ?", next,
                    Timestamp.from(Instant.now().plusSeconds(delaySeconds)), id);
            LOG.warn("Delivery event will be retried eventId={} attempts={} reason={}", id, next,
                    failure.getMessage());
        }
    }
}
