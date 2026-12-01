package com.swiftdrop.gateway.ai;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Abuse limits for {@code POST /api/v1/ai/chat}.
 *
 * <p>All limits are held in this gateway instance's memory. With several gateway instances
 * behind a load balancer, each instance enforces them separately, so the effective limits are
 * multiplied by the number of instances. See the gateway README.
 *
 * @param maxMessageLength     longest accepted message, in characters, after trimming
 * @param requestsPerWindow    accepted chat requests per user within {@code window}
 * @param window               sliding window for {@code requestsPerWindow}
 * @param maxConcurrentPerUser chat requests one user may have in progress at the same time
 * @param maxConcurrentTotal   chat requests this gateway instance runs at the same time, for all users
 */
@ConfigurationProperties("swiftdrop.ai.chat")
public record AiChatProperties(
        @DefaultValue("1000") int maxMessageLength,
        @DefaultValue("10") int requestsPerWindow,
        @DefaultValue("1m") Duration window,
        @DefaultValue("1") int maxConcurrentPerUser,
        @DefaultValue("8") int maxConcurrentTotal) {

    public AiChatProperties {
        requirePositive("max-message-length", maxMessageLength);
        requirePositive("requests-per-window", requestsPerWindow);
        requirePositive("max-concurrent-per-user", maxConcurrentPerUser);
        requirePositive("max-concurrent-total", maxConcurrentTotal);
        if (window == null || window.isZero() || window.isNegative()) {
            throw new IllegalArgumentException("swiftdrop.ai.chat.window must be a positive duration");
        }
    }

    private static void requirePositive(String name, int value) {
        if (value < 1) {
            throw new IllegalArgumentException("swiftdrop.ai.chat." + name + " must be at least 1");
        }
    }
}
