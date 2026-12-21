package com.datamine.gateway.web;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;

import java.time.Duration;
import java.util.function.LongSupplier;

/**
 * A limit of {@code perMinute} requests a minute for each key (an address, a user): a bucket per key that holds that
 * many and fills again at that rate, so a client may send that many at once and then one more as each share of the
 * minute passes. The buckets live in this gateway's memory; one that is full is forgotten after a while (it would
 * allow as much as a new one).
 */
final class RequestLimit {

    private final int perMinute;
    private final double nanosPerRequest;
    private final LongSupplier nanoTime;
    private final Cache<String, Bucket> buckets;

    RequestLimit(int perMinute, LongSupplier nanoTime) {
        this.perMinute = perMinute;
        this.nanosPerRequest = perMinute > 0 ? Duration.ofMinutes(1).toNanos() / (double) perMinute : 0;
        this.nanoTime = nanoTime;
        this.buckets = Caffeine.newBuilder()
                .expireAfterAccess(Duration.ofMinutes(2))
                .maximumSize(100_000)
                .build();
    }

    boolean isOff() {
        return perMinute <= 0;
    }

    /** Takes a request from the key's bucket: zero when it may go now, or how long until it may. */
    Duration take(String key) {
        if (isOff()) return Duration.ZERO;
        long now = nanoTime.getAsLong();
        return Duration.ofNanos(
                buckets.get(key, k -> new Bucket(perMinute, now)).take(now, perMinute, nanosPerRequest));
    }

    private static final class Bucket {

        private double requests;
        private long at;

        Bucket(double requests, long at) {
            this.requests = requests;
            this.at = at;
        }

        synchronized long take(long now, int capacity, double nanosPerRequest) {
            if (now > at) {
                requests = Math.min(capacity, requests + (now - at) / nanosPerRequest);
                at = now;
            }
            if (requests >= 1) {
                requests -= 1;
                return 0;
            }
            return (long) Math.ceil((1 - requests) * nanosPerRequest);
        }
    }
}
