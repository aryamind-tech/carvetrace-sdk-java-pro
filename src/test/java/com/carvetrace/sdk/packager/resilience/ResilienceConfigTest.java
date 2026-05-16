/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.packager.resilience;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import com.carvetrace.sdk.packager.resilience.ResilienceConfig.RetryPolicy;
import java.time.Duration;
import org.junit.jupiter.api.Test;

class ResilienceConfigTest {

    @Test
    void valid_retry_policy_accepted() {
        RetryPolicy p = new RetryPolicy(5,
                Duration.ofMillis(100),
                Duration.ofSeconds(5),
                Duration.ofSeconds(30),
                2.0);
        assertEquals(5, p.maxAttempts());
        assertEquals(Duration.ofMillis(100), p.initialBackoff());
        assertEquals(Duration.ofSeconds(5), p.maxBackoff());
        assertEquals(Duration.ofSeconds(30), p.attemptTimeout());
        assertEquals(2.0, p.multiplier());
    }

    @Test
    void max_attempts_must_be_positive() {
        assertThrows(IllegalArgumentException.class, () -> new RetryPolicy(
                0,
                Duration.ofMillis(100),
                Duration.ofSeconds(5),
                Duration.ofSeconds(30),
                2.0));
    }

    @Test
    void initial_backoff_must_be_positive() {
        assertThrows(IllegalArgumentException.class, () -> new RetryPolicy(
                5,
                Duration.ZERO,
                Duration.ofSeconds(5),
                Duration.ofSeconds(30),
                2.0));
    }

    @Test
    void max_backoff_must_be_at_least_initial() {
        assertThrows(IllegalArgumentException.class, () -> new RetryPolicy(
                5,
                Duration.ofSeconds(10),
                Duration.ofMillis(100),  // less than initial
                Duration.ofSeconds(30),
                2.0));
    }

    @Test
    void multiplier_must_be_at_least_one() {
        assertThrows(IllegalArgumentException.class, () -> new RetryPolicy(
                5,
                Duration.ofMillis(100),
                Duration.ofSeconds(5),
                Duration.ofSeconds(30),
                0.5));  // constant backoff anti-pattern
    }

    @Test
    void resilience_config_record_accessors() {
        RetryPolicy kafka = new RetryPolicy(10, Duration.ofMillis(100), Duration.ofSeconds(5),
                Duration.ofSeconds(30), 2.0);
        RetryPolicy s3 = new RetryPolicy(5, Duration.ofMillis(500), Duration.ofSeconds(30),
                Duration.ofSeconds(60), 2.0);
        ResilienceConfig cfg = new ResilienceConfig(kafka, s3);
        assertEquals(kafka, cfg.kafkaPoll());
        assertEquals(s3, cfg.s3Write());
    }
}
