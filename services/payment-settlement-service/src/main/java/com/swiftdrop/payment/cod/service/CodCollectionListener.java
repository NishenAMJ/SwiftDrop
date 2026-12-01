package com.swiftdrop.payment.cod.service;

import com.rabbitmq.client.Channel;
import com.swiftdrop.payment.config.TransientRetryDelay;
import java.nio.charset.StandardCharsets;
import org.slf4j.*;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

@Component
@ConditionalOnProperty(name = "payment.cod.consumer.enabled", havingValue = "true")
public class CodCollectionListener {
    private static final Logger LOG = LoggerFactory.getLogger(CodCollectionListener.class);
    private final JsonMapper json;
    private final CodCollectionService service;
    private final TransientRetryDelay retryDelay;

    public CodCollectionListener(JsonMapper json, CodCollectionService service, TransientRetryDelay retryDelay) {
        this.json = json;
        this.service = service;
        this.retryDelay = retryDelay;
    }

    @RabbitListener(queues = "payment-settlement-service.cod", ackMode = "MANUAL")
    public void receive(Message message, Channel channel) throws Exception {
        long tag = message.getMessageProperties().getDeliveryTag();
        CodCollectedEvent event;
        try {
            event = json.readValue(new String(message.getBody(), StandardCharsets.UTF_8), CodCollectedEvent.class);
        } catch (Exception malformed) {
            LOG.warn("Dead-lettering malformed COD event messageId={}",
                message.getMessageProperties().getMessageId());
            channel.basicReject(tag, false);
            return;
        }

        String messageId = message.getMessageProperties().getMessageId();
        if (event.eventId() == null || !event.eventId().toString().equals(messageId)) {
            LOG.warn("Dead-lettering COD event whose AMQP message_id does not match its eventId");
            channel.basicReject(tag, false);
            return;
        }

        try {
            service.record(event);
            channel.basicAck(tag, false);
        } catch (InvalidCodEvent invalid) {
            LOG.warn("Dead-lettering invalid COD event eventId={} reason={}", event.eventId(), invalid.getMessage());
            channel.basicReject(tag, false);
        } catch (DataIntegrityViolationException concurrentInsert) {
            // Usually the same event delivered twice at once: the other delivery committed first. Retrying
            // takes the replay path, which acks an identical copy and dead-letters a conflicting one.
            LOG.warn("Requeueing COD event after a concurrent insert eventId={}", event.eventId());
            retryDelay.pause();
            channel.basicNack(tag, false, true);
        } catch (RuntimeException transientFailure) {
            LOG.warn("Requeueing COD event after processing failure eventId={} type={} delayMs={}",
                event.eventId(), transientFailure.getClass().getSimpleName(), retryDelay.delayMillis());
            retryDelay.pause();
            channel.basicNack(tag, false, true);
        }
    }
}
