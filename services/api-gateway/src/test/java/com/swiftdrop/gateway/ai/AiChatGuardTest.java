package com.swiftdrop.gateway.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

class AiChatGuardTest {

    private final MutableClock clock = new MutableClock(Instant.parse("2026-12-01T10:00:00Z"));

    @Test
    void allowsUpToTheLimitThenRejectsWithTimeUntilTheOldestRequestLeavesTheWindow() {
        AiChatGuard guard = guard(3, Duration.ofSeconds(60), 5, 10);

        release(guard.tryAcquire("user-1"));
        clock.advance(Duration.ofSeconds(10));
        release(guard.tryAcquire("user-1"));
        release(guard.tryAcquire("user-1"));

        AiChatGuard.Decision limited = guard.tryAcquire("user-1");
        assertThat(limited.outcome()).isEqualTo(AiChatGuard.Outcome.RATE_LIMITED);
        assertThat(limited.permit()).isNull();
        assertThat(limited.retryAfterSeconds()).isEqualTo(50);
    }

    @Test
    void windowSlidesSoOldRequestsStopCounting() {
        AiChatGuard guard = guard(2, Duration.ofSeconds(60), 5, 10);
        release(guard.tryAcquire("user-1"));
        clock.advance(Duration.ofSeconds(30));
        release(guard.tryAcquire("user-1"));
        assertThat(guard.tryAcquire("user-1").isAllowed()).isFalse();

        clock.advance(Duration.ofSeconds(30));

        assertThat(guard.tryAcquire("user-1").isAllowed()).isTrue();
    }

    @Test
    void rejectedRequestsDoNotExtendTheWindow() {
        AiChatGuard guard = guard(1, Duration.ofSeconds(60), 5, 10);
        release(guard.tryAcquire("user-1"));
        for (int i = 0; i < 5; i++) {
            clock.advance(Duration.ofSeconds(10));
            assertThat(guard.tryAcquire("user-1").isAllowed()).isFalse();
        }

        clock.advance(Duration.ofSeconds(10));

        assertThat(guard.tryAcquire("user-1").isAllowed()).isTrue();
    }

    @Test
    void retryAfterIsRoundedUpAndNeverBelowOneSecond() {
        AiChatGuard guard = guard(1, Duration.ofSeconds(60), 5, 10);
        release(guard.tryAcquire("user-1"));

        clock.advance(Duration.ofMillis(59_500));
        assertThat(guard.tryAcquire("user-1").retryAfterSeconds()).isEqualTo(1);

        clock.advance(Duration.ofMillis(-30_000));
        assertThat(guard.tryAcquire("user-1").retryAfterSeconds()).isEqualTo(31);
    }

    @Test
    void limitsAreKeptSeparatelyForEachUser() {
        AiChatGuard guard = guard(1, Duration.ofMinutes(1), 1, 10);
        release(guard.tryAcquire("user-1"));

        assertThat(guard.tryAcquire("user-1").isAllowed()).isFalse();
        assertThat(guard.tryAcquire("user-2").isAllowed()).isTrue();
    }

    @Test
    void limitsConcurrentRequestsPerUserUntilAPermitIsReleased() {
        AiChatGuard guard = guard(10, Duration.ofMinutes(1), 2, 10);
        AiChatGuard.Decision first = guard.tryAcquire("user-1");
        AiChatGuard.Decision second = guard.tryAcquire("user-1");

        assertThat(guard.tryAcquire("user-1").outcome()).isEqualTo(AiChatGuard.Outcome.USER_BUSY);

        first.permit().release();
        assertThat(guard.tryAcquire("user-1").isAllowed()).isTrue();
        assertThat(second.isAllowed()).isTrue();
    }

    @Test
    void limitsTotalConcurrentRequestsAcrossUsers() {
        AiChatGuard guard = guard(10, Duration.ofMinutes(1), 1, 2);
        AiChatGuard.Decision first = guard.tryAcquire("user-1");
        guard.tryAcquire("user-2");

        assertThat(guard.tryAcquire("user-3").outcome()).isEqualTo(AiChatGuard.Outcome.SERVICE_BUSY);

        first.permit().release();
        assertThat(guard.tryAcquire("user-3").isAllowed()).isTrue();
    }

    @Test
    void releasingAPermitTwiceFreesOnlyOneSlot() {
        AiChatGuard guard = guard(10, Duration.ofMinutes(1), 1, 1);
        AiChatGuard.Decision first = guard.tryAcquire("user-1");
        first.permit().release();
        first.permit().release();

        AiChatGuard.Decision second = guard.tryAcquire("user-2");
        assertThat(second.isAllowed()).isTrue();
        assertThat(guard.tryAcquire("user-3").outcome()).isEqualTo(AiChatGuard.Outcome.SERVICE_BUSY);
    }

    @Test
    void rejectionsWhileBusyDoNotCountTowardsTheRateLimit() {
        AiChatGuard guard = guard(2, Duration.ofMinutes(1), 1, 10);
        AiChatGuard.Decision inFlight = guard.tryAcquire("user-1");
        for (int i = 0; i < 5; i++) {
            assertThat(guard.tryAcquire("user-1").outcome()).isEqualTo(AiChatGuard.Outcome.USER_BUSY);
        }
        inFlight.permit().release();

        assertThat(guard.tryAcquire("user-1").isAllowed()).isTrue();
    }

    @Test
    void forgetsUsersOnceTheirWindowHasPassedAndNothingIsInFlight() {
        AiChatGuard guard = guard(1000, Duration.ofSeconds(10), 1, 10);
        for (int i = 0; i < 300; i++) {
            release(guard.tryAcquire("user-" + i));
        }
        assertThat(guard.trackedUsers()).isEqualTo(300);

        clock.advance(Duration.ofSeconds(11));
        // Eviction runs every 256 calls, so enough later calls guarantee at least one pass.
        for (int i = 0; i < 256; i++) {
            release(guard.tryAcquire("active-user"));
        }

        assertThat(guard.trackedUsers()).isEqualTo(1);
    }

    @Test
    void neverLetsMoreRequestsThroughThanTheLimitUnderContention() throws Exception {
        AiChatGuard guard = guard(5, Duration.ofMinutes(1), 100, 100);
        ExecutorService pool = Executors.newFixedThreadPool(16);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Boolean>> results = new ArrayList<>();
        try {
            for (int i = 0; i < 64; i++) {
                results.add(pool.submit(() -> {
                    start.await();
                    AiChatGuard.Decision decision = guard.tryAcquire("user-1");
                    release(decision);
                    return decision.isAllowed();
                }));
            }
            start.countDown();
            int allowed = 0;
            for (Future<Boolean> result : results) {
                if (result.get(10, TimeUnit.SECONDS)) {
                    allowed++;
                }
            }
            assertThat(allowed).isEqualTo(5);
        } finally {
            pool.shutdownNow();
        }
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "  "})
    void requiresAUserKey(String key) {
        AiChatGuard guard = guard(1, Duration.ofMinutes(1), 1, 1);

        assertThatThrownBy(() -> guard.tryAcquire(key)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void propertiesRejectNonPositiveLimits() {
        assertThatThrownBy(() -> new AiChatProperties(0, 1, Duration.ofMinutes(1), 1, 1))
                .hasMessageContaining("max-message-length");
        assertThatThrownBy(() -> new AiChatProperties(1, 0, Duration.ofMinutes(1), 1, 1))
                .hasMessageContaining("requests-per-window");
        assertThatThrownBy(() -> new AiChatProperties(1, 1, Duration.ZERO, 1, 1))
                .hasMessageContaining("window");
        assertThatThrownBy(() -> new AiChatProperties(1, 1, Duration.ofMinutes(1), 0, 1))
                .hasMessageContaining("max-concurrent-per-user");
        assertThatThrownBy(() -> new AiChatProperties(1, 1, Duration.ofMinutes(1), 1, 0))
                .hasMessageContaining("max-concurrent-total");
    }

    private AiChatGuard guard(int perWindow, Duration window, int perUser, int total) {
        return new AiChatGuard(new AiChatProperties(1000, perWindow, window, perUser, total), clock);
    }

    private static void release(AiChatGuard.Decision decision) {
        if (decision.permit() != null) {
            decision.permit().release();
        }
    }

    private static final class MutableClock extends Clock {
        private Instant now;

        private MutableClock(Instant now) {
            this.now = now;
        }

        synchronized void advance(Duration duration) {
            now = now.plus(duration);
        }

        @Override
        public synchronized Instant instant() {
            return now;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }
    }
}
