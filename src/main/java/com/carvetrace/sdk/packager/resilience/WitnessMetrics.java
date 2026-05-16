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

/**
 * Counter SPI for the witness resilience layer (D54, prompt 09.05). Implementations register
 * Prometheus / Micrometer / OTel counters under the metric names below; a {@link #noop()}
 * implementation is provided for test contexts that do not care about metric output.
 *
 * <h2>Metric names</h2>
 *
 * <p>The names match the convention from the prompt 09.05 §6 spec table:
 *
 * <ul>
 *   <li>{@code carvetrace_witness_kafka_poll_retries_total} — emitted on each Kafka poll retry attempt.
 *   <li>{@code carvetrace_witness_kafka_poll_failures_total} — emitted when retries are exhausted on the
 *       poll path (non-retryable surfaces never increment this counter).
 *   <li>{@code carvetrace_witness_s3_write_retries_total} — emitted on each S3 write retry attempt.
 *   <li>{@code carvetrace_witness_s3_write_failures_total} — emitted when retries are exhausted on the
 *       write path.
 *   <li>{@code carvetrace_witness_s3_write_timeouts_total} — emitted when the configured per-attempt
 *       timeout fires.
 * </ul>
 *
 * <p>The witness-core decorators only know about counter names. The Micrometer-backed
 * implementation in {@link MicrometerWitnessMetrics} translates the names to {@code Counter}
 * instances on a {@link io.micrometer.core.instrument.MeterRegistry}.
 */
public interface WitnessMetrics {

    /** Increment the named counter by {@code 1}. Implementations must be thread-safe. */
    void increment(String counterName);

    /**
     * A {@link WitnessMetrics} that drops every increment — used in tests / minimal deployments.
     */
    static WitnessMetrics noop() {
        return name -> {};
    }
}
