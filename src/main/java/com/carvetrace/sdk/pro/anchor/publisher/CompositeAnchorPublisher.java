/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.pro.anchor.publisher;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * v0.2.7 — fan-out aggregator that invokes N {@link AnchorPublisher}s in parallel with a
 * per-target timeout. Each publisher runs on a worker pool ; one slow publisher does not block
 * the others. Per-target outcomes and timing are recorded as Micrometer metrics. A failing
 * target does not abort the publish to other targets.
 *
 * <p>The composite is itself an {@link AnchorPublisher} : it can nest (composites of composites)
 * even though there is no production reason to do so today.
 *
 * <p>Metrics emitted :
 *
 * <ul>
 *   <li>{@code carvetrace_anchor_publisher_publish_total{publisher_id, outcome="success"|"failure"|"timeout"}}
 *   <li>{@code carvetrace_anchor_publisher_publish_duration_seconds{publisher_id}}
 * </ul>
 */
public final class CompositeAnchorPublisher implements AnchorPublisher, AutoCloseable {

    private static final Logger LOG = Logger.getLogger(CompositeAnchorPublisher.class.getName());

    private final String publisherId;
    private final List<AnchorPublisher> targets;
    private final Duration perTargetTimeout;
    private final ExecutorService executor;
    private final MeterRegistry meterRegistry;
    private final boolean executorOwned;

    private final Map<String, Counter> successCounters = new HashMap<>();
    private final Map<String, Counter> failureCounters = new HashMap<>();
    private final Map<String, Counter> timeoutCounters = new HashMap<>();
    private final Map<String, Timer> durationTimers = new HashMap<>();
    // v0.2.10 — per-target last-success / last-failure wall-clock timestamps for the REST surface.
    private final Map<String, java.util.concurrent.atomic.AtomicReference<java.time.Instant>>
            lastSuccessAt = new HashMap<>();
    private final Map<String, java.util.concurrent.atomic.AtomicReference<java.time.Instant>>
            lastFailureAt = new HashMap<>();

    public CompositeAnchorPublisher(
            String publisherId,
            List<AnchorPublisher> targets,
            Duration perTargetTimeout,
            MeterRegistry meterRegistry) {
        this(publisherId, targets, perTargetTimeout, meterRegistry, defaultExecutor(targets.size()), true);
    }

    public CompositeAnchorPublisher(
            String publisherId,
            List<AnchorPublisher> targets,
            Duration perTargetTimeout,
            MeterRegistry meterRegistry,
            ExecutorService executor,
            boolean ownsExecutor) {
        this.publisherId = Objects.requireNonNull(publisherId, "publisherId");
        this.targets = List.copyOf(Objects.requireNonNull(targets, "targets"));
        this.perTargetTimeout = Objects.requireNonNull(perTargetTimeout, "perTargetTimeout");
        this.meterRegistry = meterRegistry != null ? meterRegistry : new SimpleMeterRegistry();
        this.executor = Objects.requireNonNull(executor, "executor");
        this.executorOwned = ownsExecutor;
        for (AnchorPublisher t : this.targets) {
            String id = t.publisherId();
            this.successCounters.put(
                    id,
                    Counter.builder("carvetrace_anchor_publisher_publish_total")
                            .tag("publisher_id", id)
                            .tag("outcome", "success")
                            .register(this.meterRegistry));
            this.failureCounters.put(
                    id,
                    Counter.builder("carvetrace_anchor_publisher_publish_total")
                            .tag("publisher_id", id)
                            .tag("outcome", "failure")
                            .register(this.meterRegistry));
            this.timeoutCounters.put(
                    id,
                    Counter.builder("carvetrace_anchor_publisher_publish_total")
                            .tag("publisher_id", id)
                            .tag("outcome", "timeout")
                            .register(this.meterRegistry));
            this.durationTimers.put(
                    id,
                    Timer.builder("carvetrace_anchor_publisher_publish_duration_seconds")
                            .tag("publisher_id", id)
                            .register(this.meterRegistry));
            this.lastSuccessAt.put(id, new java.util.concurrent.atomic.AtomicReference<>());
            this.lastFailureAt.put(id, new java.util.concurrent.atomic.AtomicReference<>());
        }
    }

    @Override
    public void publish(AnchorRecord record) throws AnchorPublisherException {
        Objects.requireNonNull(record, "record");
        List<CompletableFuture<TargetOutcome>> futures = new ArrayList<>(targets.size());
        for (AnchorPublisher target : targets) {
            Executor exec = executor;
            futures.add(
                    CompletableFuture.supplyAsync(() -> publishOne(target, record), exec));
        }
        int failures = 0;
        for (int idx = 0; idx < futures.size(); idx++) {
            CompletableFuture<TargetOutcome> f = futures.get(idx);
            String targetId = targets.get(idx).publisherId();
            TargetOutcome o;
            try {
                o = f.get(perTargetTimeout.toMillis(), TimeUnit.MILLISECONDS);
            } catch (TimeoutException te) {
                f.cancel(true);
                timeoutCounters.get(targetId).increment();
                LOG.log(
                        Level.WARNING,
                        "anchor publisher "
                                + targetId
                                + " timed out after "
                                + perTargetTimeout.toMillis()
                                + "ms");
                failures++;
                continue;
            } catch (Exception e) {
                LOG.log(Level.WARNING, "publisher future failed: " + e.getMessage(), e);
                failures++;
                continue;
            }
            if (!o.success()) failures++;
        }
        if (failures == targets.size() && !targets.isEmpty()) {
            throw new AnchorPublisherException(
                    "composite publisher " + publisherId + " : all "
                            + targets.size()
                            + " targets failed for record seq="
                            + record.seq());
        }
        // Partial failures do NOT throw — by design. The successful publishers are sufficient
        // for the detection guarantee.
    }

    @Override
    public String publisherId() {
        return publisherId;
    }

    public List<AnchorPublisher> targets() {
        return targets;
    }

    /**
     * v0.2.10 — per-target observability snapshot. Each entry carries the target's id and the
     * cumulative success / failure / timeout counts pulled from the underlying Micrometer
     * counters plus the last wall-clock success / failure instants.
     */
    public List<PublisherStatus> statuses() {
        List<PublisherStatus> out = new ArrayList<>(targets.size());
        for (AnchorPublisher t : targets) {
            String id = t.publisherId();
            out.add(
                    new PublisherStatus(
                            id,
                            (long) successCounters.get(id).count(),
                            (long) failureCounters.get(id).count(),
                            (long) timeoutCounters.get(id).count(),
                            lastSuccessAt.get(id).get(),
                            lastFailureAt.get(id).get()));
        }
        return out;
    }

    /** Per-target observability snapshot used by the REST surface (v0.2.10). */
    public record PublisherStatus(
            String publisherId,
            long successTotal,
            long failureTotal,
            long timeoutTotal,
            java.time.Instant lastSuccessAt,
            java.time.Instant lastFailureAt) {}

    @Override
    public void close() {
        if (executorOwned && executor != null) {
            executor.shutdownNow();
        }
    }

    private TargetOutcome publishOne(AnchorPublisher target, AnchorRecord record) {
        // This method already runs on the composite's executor (one slot per target). The
        // per-target timeout is enforced by the OUTER get(...) at the call-site (publish()) ;
        // here we just delegate to the target synchronously. Well-behaved publishers honour
        // their own internal timeout (HTTP request timeout for webhook, socket timeout for
        // syslog, etc.) so we do not need a second-level future-based timeout that would
        // deadlock against this same executor.
        String id = target.publisherId();
        Timer.Sample sample = Timer.start();
        try {
            target.publish(record);
            successCounters.get(id).increment();
            sample.stop(durationTimers.get(id));
            lastSuccessAt.get(id).set(java.time.Instant.now());
            return new TargetOutcome(id, true);
        } catch (Exception e) {
            failureCounters.get(id).increment();
            sample.stop(durationTimers.get(id));
            lastFailureAt.get(id).set(java.time.Instant.now());
            LOG.log(
                    Level.WARNING,
                    "anchor publisher " + id + " failed: " + unwrap(e).getMessage());
            return new TargetOutcome(id, false);
        }
    }

    private static Throwable unwrap(Throwable t) {
        return t.getCause() != null ? t.getCause() : t;
    }

    private static ExecutorService defaultExecutor(int targetCount) {
        int threads = Math.max(2, targetCount);
        return Executors.newFixedThreadPool(
                threads,
                r -> {
                    Thread t = new Thread(r, "carvetrace-anchor-publisher");
                    t.setDaemon(true);
                    return t;
                });
    }

    record TargetOutcome(String publisherId, boolean success) {}
}
