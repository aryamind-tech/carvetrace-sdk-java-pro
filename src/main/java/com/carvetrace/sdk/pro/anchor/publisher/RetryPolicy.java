/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.pro.anchor.publisher;

import java.time.Duration;

/**
 * v0.2.11 — retry policy for {@link CompositeAnchorPublisher} when a target fails. Exponential
 * backoff capped at {@code 60s}. {@code maxAttempts == 1} disables retry entirely.
 *
 * @param maxAttempts total attempts including the initial try (1 = no retry, 3 = initial + 2 retries)
 * @param initialBackoff first retry delay ; doubled on each subsequent retry
 * @param dlqCapacity maximum number of pending retry entries per target ; older entries dropped
 *     when full
 */
public record RetryPolicy(int maxAttempts, Duration initialBackoff, int dlqCapacity) {

    public RetryPolicy {
        if (maxAttempts < 1) maxAttempts = 1;
        if (initialBackoff == null || initialBackoff.isNegative() || initialBackoff.isZero()) {
            initialBackoff = Duration.ofSeconds(1);
        }
        if (dlqCapacity <= 0) dlqCapacity = 1000;
    }

    public static RetryPolicy defaults() {
        return new RetryPolicy(3, Duration.ofSeconds(1), 1000);
    }

    /** No-retry policy : first failure is the final failure. */
    public static RetryPolicy noRetry() {
        return new RetryPolicy(1, Duration.ofSeconds(1), 0);
    }

    /** Compute the next-attempt delay for a given attempt count (1-based : 1 is the first retry). */
    public Duration backoffFor(int retryNumber) {
        long ms = initialBackoff.toMillis() * (1L << Math.min(retryNumber, 10));
        return Duration.ofMillis(Math.min(ms, 60_000L));
    }
}
