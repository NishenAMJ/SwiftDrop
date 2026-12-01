package com.swiftdrop.gateway.ai;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Per-user rate limit and concurrency limits for the AI chat endpoint.
 *
 * <p>Callers must pass a user key taken from the validated access token (the JWT subject),
 * never from request headers, parameters or the body, so a client cannot pick another key to
 * escape its limit.
 *
 * <p>State lives in this instance's memory only. It is lost on restart and is not shared
 * between gateway instances.
 */
@Component
public class AiChatGuard {

    private static final int EVICTION_INTERVAL = 256;

    private final int requestsPerWindow;
    private final Duration window;
    private final int maxConcurrentPerUser;
    private final Semaphore totalPermits;
    private final Clock clock;
    private final ConcurrentHashMap<String, UserState> users = new ConcurrentHashMap<>();
    private final AtomicInteger callsSinceEviction = new AtomicInteger();

    @Autowired
    public AiChatGuard(AiChatProperties properties) {
        this(properties, Clock.systemUTC());
    }

    AiChatGuard(AiChatProperties properties, Clock clock) {
        this.requestsPerWindow = properties.requestsPerWindow();
        this.window = properties.window();
        this.maxConcurrentPerUser = properties.maxConcurrentPerUser();
        this.totalPermits = new Semaphore(properties.maxConcurrentTotal());
        this.clock = clock;
    }

    /**
     * Decides whether {@code userKey} may start a chat request now. When allowed, the caller
     * must release the returned permit once the request has finished.
     */
    public Decision tryAcquire(String userKey) {
        if (userKey == null || userKey.isBlank()) {
            throw new IllegalArgumentException("userKey is required");
        }
        Instant now = clock.instant();
        evictIdleUsersOccasionally(now);

        AtomicReference<Decision> result = new AtomicReference<>();
        users.compute(userKey, (key, existing) -> {
            UserState state = existing == null ? new UserState() : existing;
            state.pruneBefore(now.minus(window));
            if (state.recent.size() >= requestsPerWindow) {
                Duration retryAfter = Duration.between(now, state.recent.peekFirst().plus(window));
                result.set(Decision.rejected(Outcome.RATE_LIMITED, retryAfter));
            } else if (state.active >= maxConcurrentPerUser) {
                result.set(Decision.rejected(Outcome.USER_BUSY, Duration.ZERO));
            } else if (!totalPermits.tryAcquire()) {
                result.set(Decision.rejected(Outcome.SERVICE_BUSY, Duration.ZERO));
            } else {
                state.recent.addLast(now);
                state.active++;
                result.set(Decision.allowed(new Permit(key)));
            }
            return state.isIdle() ? null : state;
        });
        return result.get();
    }

    /** Number of users currently tracked; for tests and diagnostics. */
    int trackedUsers() {
        return users.size();
    }

    private void evictIdleUsersOccasionally(Instant now) {
        if (callsSinceEviction.incrementAndGet() < EVICTION_INTERVAL) {
            return;
        }
        callsSinceEviction.set(0);
        Instant cutoff = now.minus(window);
        for (String key : users.keySet()) {
            users.computeIfPresent(key, (k, state) -> {
                state.pruneBefore(cutoff);
                return state.isIdle() ? null : state;
            });
        }
    }

    private void release(String userKey) {
        users.computeIfPresent(userKey, (key, state) -> {
            state.active = Math.max(0, state.active - 1);
            return state.isIdle() ? null : state;
        });
        totalPermits.release();
    }

    public enum Outcome {
        ALLOWED,
        /** The user has used up the requests allowed in the current window. */
        RATE_LIMITED,
        /** The user already has the maximum number of chat requests in progress. */
        USER_BUSY,
        /** This gateway instance is already running its maximum number of chat requests. */
        SERVICE_BUSY
    }

    public record Decision(Outcome outcome, Duration retryAfter, Permit permit) {

        static Decision allowed(Permit permit) {
            return new Decision(Outcome.ALLOWED, Duration.ZERO, permit);
        }

        static Decision rejected(Outcome outcome, Duration retryAfter) {
            return new Decision(outcome, retryAfter.isNegative() ? Duration.ZERO : retryAfter, null);
        }

        public boolean isAllowed() {
            return outcome == Outcome.ALLOWED;
        }

        /** Whole seconds to wait before retrying, at least 1. */
        public long retryAfterSeconds() {
            long seconds = retryAfter.toSeconds() + (retryAfter.toNanosPart() > 0 ? 1 : 0);
            return Math.max(1, seconds);
        }
    }

    /** Held while a chat request runs. Releasing more than once has no further effect. */
    public final class Permit {
        private final String userKey;
        private final AtomicBoolean released = new AtomicBoolean();
        private final AtomicBoolean started = new AtomicBoolean();

        private Permit(String userKey) {
            this.userKey = userKey;
        }

        public void markStarted() {
            started.set(true);
        }

        public boolean isStarted() {
            return started.get();
        }

        public void release() {
            if (released.compareAndSet(false, true)) {
                AiChatGuard.this.release(userKey);
            }
        }
    }

    private static final class UserState {
        private final Deque<Instant> recent = new ArrayDeque<>();
        private int active;

        private void pruneBefore(Instant cutoff) {
            while (!recent.isEmpty() && !recent.peekFirst().isAfter(cutoff)) {
                recent.pollFirst();
            }
        }

        private boolean isIdle() {
            return active == 0 && recent.isEmpty();
        }
    }
}
