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

import com.carvetrace.sdk.packager.EventSource;
import com.carvetrace.sdk.packager.OffsetCommittable;
import com.carvetrace.sdk.packager.RawEvent;
import com.carvetrace.sdk.packager.resilience.ResilienceConfig.RetryPolicy;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * {@link EventSource} decorator that adds retry-with-exponential-backoff around the polling loop
 * (D54, prompt 09.05 §3 — Witness Kafka consumer resilience).
 *
 * <h2>Resilience semantics</h2>
 *
 * <p>The witness adapters' poll loop runs inside {@link EventSource#start} and blocks for the
 * lifetime of the source. When it raises a retryable {@link RuntimeException} (network blip, broker
 * unavailable, transient deserialisation error, etc.), this decorator:
 *
 * <ol>
 *   <li>Closes the failing source instance via {@link EventSource#close} so the underlying
 *       Kafka/CDC client releases its resources.
 *   <li>Sleeps for the next exponential-backoff interval, capped by {@link
 *       RetryPolicy#maxBackoff()}.
 *   <li>Builds a fresh source instance from the supplied {@link Supplier} and resumes the poll.
 * </ol>
 *
 * <p>Fatal errors (per {@link RetryableClassifier}) propagate immediately — there is no value in
 * retrying a configuration mistake.
 *
 * <h2>Why a fresh instance per attempt</h2>
 *
 * <p>The Kafka consumer is single-shot: once {@code poll()} has thrown a non-recoverable {@code
 * KafkaException}, the {@code KafkaConsumer} object must be closed and recreated. Wrapping the
 * source as a {@link Supplier} lets the decorator rebuild it transparently; the adapter is unaware
 * of the retry layer.
 *
 * <h2>OffsetCommittable preservation</h2>
 *
 * <p>The decorator implements {@link OffsetCommittable} and forwards {@link #commitDurable(long)}
 * to the active source instance. After a restart, future commits target the fresh instance —
 * pre-restart un-committed offsets re-deliver from Kafka per the consumer's normal group-rebalance
 * contract.
 */
public final class ResilientEventSource implements EventSource, OffsetCommittable {

    private static final Logger LOG = LoggerFactory.getLogger(ResilientEventSource.class);
    private static final String COUNTER_RETRY = "carvetrace_witness_kafka_poll_retries_total";
    private static final String COUNTER_FAILURE = "carvetrace_witness_kafka_poll_failures_total";

    private final Supplier<EventSource> sourceFactory;
    private final RetryPolicy policy;
    private final WitnessMetrics metrics;
    private final AtomicBoolean closed = new AtomicBoolean(false);
    private volatile EventSource active;

    public ResilientEventSource(
            Supplier<EventSource> sourceFactory, RetryPolicy policy, WitnessMetrics metrics) {
        this.sourceFactory = Objects.requireNonNull(sourceFactory, "sourceFactory");
        this.policy = Objects.requireNonNull(policy, "policy");
        this.metrics = metrics == null ? WitnessMetrics.noop() : metrics;
    }

    @Override
    public void start(Consumer<RawEvent> callback) {
        Objects.requireNonNull(callback, "callback");
        long backoffMs = policy.initialBackoff().toMillis();
        int attempts = 0;
        while (!closed.get()) {
            EventSource current = sourceFactory.get();
            this.active = current;
            attempts++;
            try {
                current.start(callback);
                // Normal exit: source signalled end-of-stream. Done.
                return;
            } catch (RuntimeException e) {
                safeClose(current);
                if (closed.get()) {
                    return;
                }
                if (!RetryableClassifier.isRetryable(e) || attempts >= policy.maxAttempts()) {
                    metrics.increment(COUNTER_FAILURE);
                    throw e;
                }
                metrics.increment(COUNTER_RETRY);
                LOG.warn(
                        "EventSource.start raised retryable error on attempt {}/{}; restarting"
                                + " after {} ms",
                        attempts,
                        policy.maxAttempts(),
                        backoffMs,
                        e);
                sleepMillis(backoffMs);
                backoffMs =
                        Math.min(
                                policy.maxBackoff().toMillis(),
                                Math.max(
                                        policy.initialBackoff().toMillis(),
                                        (long) (backoffMs * policy.multiplier())));
            }
        }
    }

    @Override
    public void commitDurable(long upToHlc) {
        EventSource current = this.active;
        if (current instanceof OffsetCommittable c) {
            c.commitDurable(upToHlc);
        }
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        EventSource current = this.active;
        if (current != null) {
            safeClose(current);
        }
    }

    private static void safeClose(EventSource source) {
        try {
            source.close();
        } catch (RuntimeException e) {
            LOG.warn("EventSource.close raised during retry teardown", e);
        }
    }

    private static void sleepMillis(long millis) {
        if (millis <= 0) {
            return;
        }
        try {
            Thread.sleep(millis);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        }
    }
}
