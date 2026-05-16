/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 *
 * This file is part of Carvetrace commercial software.
 * Use is governed by the proprietary license at the repository root
 * (see LICENSE file). Commercial license terms apply.
 *
 * Unauthorized copying, distribution, modification, or use of this
 * file, via any medium, is strictly prohibited.
 */
package com.carvetrace.sdk.packager.resilience;

import java.time.Duration;

/**
 * Witness resilience configuration (D54, prompt 09.05). One {@link RetryPolicy} per external
 * dependency (Kafka poll, S3 write). Defaults are sensible for production; deployments tune via the
 * {@code resilience:} block in the Witness YAML config.
 *
 * <p>Defaults:
 *
 * <ul>
 *   <li>Kafka poll: 10 attempts, 100 ms initial backoff, 5 s cap, 30 s per-attempt timeout.
 *   <li>S3 write: 5 attempts, 500 ms initial backoff, 30 s cap, 60 s per-attempt timeout.
 * </ul>
 *
 * <p>Both policies use exponential backoff (multiplier 2.0) — anti-pattern from prompt 09.05 §
 * "Anti-patterns": never use constant backoff (causes thundering-herd retries on shared outages).
 */
public record ResilienceConfig(RetryPolicy kafkaPoll, RetryPolicy s3Write) {

    public ResilienceConfig {
        if (kafkaPoll == null) {
            kafkaPoll = defaultKafkaPoll();
        }
        if (s3Write == null) {
            s3Write = defaultS3Write();
        }
    }

    /** Witness-grade defaults — used when the YAML omits the {@code resilience:} block. */
    public static ResilienceConfig defaults() {
        return new ResilienceConfig(defaultKafkaPoll(), defaultS3Write());
    }

    public static RetryPolicy defaultKafkaPoll() {
        return new RetryPolicy(
                10, Duration.ofMillis(100), Duration.ofSeconds(5), Duration.ofSeconds(30), 2.0d);
    }

    public static RetryPolicy defaultS3Write() {
        return new RetryPolicy(
                5, Duration.ofMillis(500), Duration.ofSeconds(30), Duration.ofSeconds(60), 2.0d);
    }

    /**
     * Per-dependency retry knobs.
     *
     * @param maxAttempts inclusive upper bound on attempts (1 = no retry, must be {@code >= 1})
     * @param initialBackoff backoff after the first failure
     * @param maxBackoff cap on backoff growth (exponential growth, multiplier {@link #multiplier})
     * @param attemptTimeout per-attempt time-limit; total wall-clock can exceed this
     * @param multiplier exponential growth factor between consecutive backoff intervals
     */
    public record RetryPolicy(
            int maxAttempts,
            Duration initialBackoff,
            Duration maxBackoff,
            Duration attemptTimeout,
            double multiplier) {

        public RetryPolicy {
            if (maxAttempts < 1) {
                throw new IllegalArgumentException("maxAttempts must be >= 1, got " + maxAttempts);
            }
            if (initialBackoff == null || initialBackoff.isNegative() || initialBackoff.isZero()) {
                throw new IllegalArgumentException("initialBackoff must be > 0");
            }
            if (maxBackoff == null || maxBackoff.compareTo(initialBackoff) < 0) {
                throw new IllegalArgumentException("maxBackoff must be >= initialBackoff");
            }
            if (attemptTimeout == null || attemptTimeout.isNegative() || attemptTimeout.isZero()) {
                throw new IllegalArgumentException("attemptTimeout must be > 0");
            }
            if (multiplier < 1.0d) {
                throw new IllegalArgumentException(
                        "multiplier must be >= 1.0 (anti-pattern: constant backoff = thundering"
                                + " herd)");
            }
        }
    }
}
