package io.sift.broker.service;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Simple per-client-IP token-bucket rate limiter (FR-API-5, NFR-SEC-1).
 */
public final class TokenBucketRateLimiter {

    private static final class Bucket {
        double tokens;
        long lastRefillNanos;

        Bucket(double initialTokens) {
            this.tokens = initialTokens;
            this.lastRefillNanos = System.nanoTime();
        }
    }

    private final double refillPerSecond;
    private final double capacity;
    private final Map<String, Bucket> buckets = new ConcurrentHashMap<>();

    public TokenBucketRateLimiter(double refillPerSecond, double capacity) {
        this.refillPerSecond = refillPerSecond;
        this.capacity = capacity;
    }

    public boolean tryConsume(String clientKey) {
        Bucket bucket = buckets.computeIfAbsent(clientKey, k -> new Bucket(capacity));
        synchronized (bucket) {
            long now = System.nanoTime();
            double elapsedSec = (now - bucket.lastRefillNanos) / 1_000_000_000.0;
            if (elapsedSec > 0) {
                bucket.tokens = Math.min(capacity, bucket.tokens + elapsedSec * refillPerSecond);
                bucket.lastRefillNanos = now;
            }
            if (bucket.tokens >= 1.0) {
                bucket.tokens -= 1.0;
                return true;
            }
            return false;
        }
    }
}
