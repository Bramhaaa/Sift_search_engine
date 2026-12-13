package io.sift.broker.client;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Lightweight per-node circuit breaker (CLOSED -> OPEN -> HALF_OPEN) for shard RPCs.
 * Prevents cascading latency when a shard node is unresponsive.
 */
public final class ShardCircuitBreaker {

    public enum State { CLOSED, OPEN, HALF_OPEN }

    private static final class NodeBreaker {
        final AtomicInteger consecutiveFailures = new AtomicInteger(0);
        final AtomicLong openedAtNanos = new AtomicLong(0L);
        volatile State state = State.CLOSED;
    }

    private final int failureThreshold;
    private final long openDurationNanos;
    private final Map<String, NodeBreaker> breakers = new ConcurrentHashMap<>();

    public ShardCircuitBreaker() {
        this(5, Duration.ofSeconds(5));
    }

    public ShardCircuitBreaker(int failureThreshold, Duration openDuration) {
        this.failureThreshold = failureThreshold;
        this.openDurationNanos = openDuration.toNanos();
    }

    public boolean allowRequest(String nodeUrl) {
        NodeBreaker nb = breakers.get(nodeUrl);
        if (nb == null || nb.state == State.CLOSED) {
            return true;
        }
        if (nb.state == State.OPEN) {
            if (System.nanoTime() - nb.openedAtNanos.get() >= openDurationNanos) {
                nb.state = State.HALF_OPEN;
                return true;
            }
            return false;
        }
        return true; // HALF_OPEN probe allowed
    }

    public void recordSuccess(String nodeUrl) {
        NodeBreaker nb = breakers.get(nodeUrl);
        if (nb != null) {
            nb.consecutiveFailures.set(0);
            nb.state = State.CLOSED;
        }
    }

    public void recordFailure(String nodeUrl) {
        NodeBreaker nb = breakers.computeIfAbsent(nodeUrl, k -> new NodeBreaker());
        int failures = nb.consecutiveFailures.incrementAndGet();
        if (failures >= failureThreshold || nb.state == State.HALF_OPEN) {
            nb.state = State.OPEN;
            nb.openedAtNanos.set(System.nanoTime());
        }
    }

    public State state(String nodeUrl) {
        NodeBreaker nb = breakers.get(nodeUrl);
        if (nb == null) return State.CLOSED;
        if (nb.state == State.OPEN && System.nanoTime() - nb.openedAtNanos.get() >= openDurationNanos) {
            return State.HALF_OPEN;
        }
        return nb.state;
    }
}
