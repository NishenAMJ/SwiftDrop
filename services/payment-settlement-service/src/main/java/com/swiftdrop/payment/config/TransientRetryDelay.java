package com.swiftdrop.payment.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Pause before a queue listener hands a message back after a temporary failure (database or Parcel &
 * Pricing unavailable). Without it the broker redelivers immediately and the listener spins on the same
 * message, flooding logs and the failing dependency. Blocking the listener thread is deliberate: it
 * also stops the consumer taking more messages while the dependency is down.
 *
 * <p>Messages are never dead-lettered for a temporary failure, so nothing is lost; only messages that
 * can never succeed (invalid or conflicting) go to the dead-letter queue.
 */
@Component
public class TransientRetryDelay {

    private final long delayMillis;

    public TransientRetryDelay(@Value("${payment.consumers.transient-retry-delay-ms:5000}") long delayMillis) {
        if (delayMillis < 0) {
            throw new IllegalArgumentException("payment.consumers.transient-retry-delay-ms must not be negative");
        }
        this.delayMillis = delayMillis;
    }

    public long delayMillis() {
        return delayMillis;
    }

    public void pause() {
        if (delayMillis == 0) {
            return;
        }
        try {
            Thread.sleep(delayMillis);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }
}
