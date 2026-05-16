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

/**
 * Resilience patterns for the witness ingestion / write pipeline (D54, prompt 09.05). Adds
 * retry-with-exponential-backoff plus per-attempt timeouts on the two external dependencies the
 * witness owns: the {@code EventSource} poll loop (Kafka, CDC) and the {@code CarvePackagerWriter} write
 * path (S3, filesystem).
 *
 * <p>The decorators are {@code Resilience4j}-backed where the library makes sense (retry budgets,
 * exponential interval functions); the timeout layer uses a daemon executor service rather than
 * {@code resilience4j-timelimiter} to keep the witness core free of the {@code ScheduledExecutor}
 * lifecycle that the time-limiter requires.
 *
 * <p>Metrics flow through the {@link com.carvetrace.sdk.packager.resilience.WitnessMetrics} SPI; the
 * default implementation is Micrometer-backed and ships with the witness server. Counter names
 * match the prompt 09.05 §6 spec table: {@code carvetrace_witness_kafka_poll_retries_total}, {@code
 * carvetrace_witness_s3_write_retries_total}, {@code carvetrace_witness_s3_write_failures_total}, {@code
 * carvetrace_witness_s3_write_timeouts_total}.
 *
 * <p>Circuit breaker is intentionally <em>not</em> wired here. The Kafka client carries its own
 * retry/backoff for transient broker errors; layering a circuit breaker on top would mask the
 * Kafka-side semantics. The Native-Mode gRPC-to-Store path (post-MVP for the witness sink) is the
 * appropriate place for a circuit breaker; that integration lands in a future prompt.
 */
package com.carvetrace.sdk.packager.resilience;
