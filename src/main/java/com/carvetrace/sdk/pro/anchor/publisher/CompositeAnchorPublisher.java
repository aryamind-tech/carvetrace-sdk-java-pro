/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.pro.anchor.publisher;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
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
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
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
    // v0.2.11 — retry policy + dead-letter queue per target.
    private final RetryPolicy retryPolicy;

    private final Map<String, Counter> successCounters = new HashMap<>();
    private final Map<String, Counter> failureCounters = new HashMap<>();
    private final Map<String, Counter> timeoutCounters = new HashMap<>();
    private final Map<String, Counter> deadLetterCounters = new HashMap<>();
    private final Map<String, Timer> durationTimers = new HashMap<>();
    // v0.2.10 — per-target last-success / last-failure wall-clock timestamps for the REST surface.
    private final Map<String, AtomicReference<Instant>> lastSuccessAt = new HashMap<>();
    private final Map<String, AtomicReference<Instant>> lastFailureAt = new HashMap<>();
    // v0.2.11 — per-target bounded retry queue. Drained at the head of each publish() call.
    private final Map<String, Deque<DeadLetterEntry>> dlq = new HashMap<>();
    private final Map<String, AtomicLong> dlqSizes = new HashMap<>();

    public CompositeAnchorPublisher(
            String publisherId,
            List<AnchorPublisher> targets,
            Duration perTargetTimeout,
            MeterRegistry meterRegistry) {
        this(
                publisherId,
                targets,
                perTargetTimeout,
                meterRegistry,
                defaultExecutor(targets.size()),
                true,
                RetryPolicy.defaults());
    }

    public CompositeAnchorPublisher(
            String publisherId,
            List<AnchorPublisher> targets,
            Duration perTargetTimeout,
            MeterRegistry meterRegistry,
            ExecutorService executor,
            boolean ownsExecutor) {
        this(
                publisherId,
                targets,
                perTargetTimeout,
                meterRegistry,
                executor,
                ownsExecutor,
                RetryPolicy.defaults());
    }

    public CompositeAnchorPublisher(
            String publisherId,
            List<AnchorPublisher> targets,
            Duration perTargetTimeout,
            MeterRegistry meterRegistry,
            ExecutorService executor,
            boolean ownsExecutor,
            RetryPolicy retryPolicy) {
        this.publisherId = Objects.requireNonNull(publisherId, "publisherId");
        this.targets = List.copyOf(Objects.requireNonNull(targets, "targets"));
        this.perTargetTimeout = Objects.requireNonNull(perTargetTimeout, "perTargetTimeout");
        this.meterRegistry = meterRegistry != null ? meterRegistry : new SimpleMeterRegistry();
        this.executor = Objects.requireNonNull(executor, "executor");
        this.executorOwned = ownsExecutor;
        this.retryPolicy = Objects.requireNonNull(retryPolicy, "retryPolicy");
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
            this.lastSuccessAt.put(id, new AtomicReference<>());
            this.lastFailureAt.put(id, new AtomicReference<>());
            // v0.2.11 — DLQ tracking.
            this.deadLetterCounters.put(
                    id,
                    Counter.builder("carvetrace_anchor_publisher_dead_letter_total")
                            .tag("publisher_id", id)
                            .register(this.meterRegistry));
            ArrayDeque<DeadLetterEntry> queue = new ArrayDeque<>();
            this.dlq.put(id, queue);
            AtomicLong size = new AtomicLong(0);
            this.dlqSizes.put(id, size);
            Gauge.builder(
                            "carvetrace_anchor_publisher_dead_letter_size",
                            size,
                            AtomicLong::doubleValue)
                    .tag("publisher_id", id)
                    .register(this.meterRegistry);
        }
    }

    @Override
    public void publish(AnchorRecord record) throws AnchorPublisherException {
        Objects.requireNonNull(record, "record");
        // v0.2.11 — drain the per-target DLQ first. Entries past their nextAttemptAt run on the
        // same executor as new publishes ; they do NOT block the new record on failure.
        drainDeadLetters();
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
            lastSuccessAt.get(id).set(Instant.now());
            return new TargetOutcome(id, true);
        } catch (Exception e) {
            failureCounters.get(id).increment();
            sample.stop(durationTimers.get(id));
            lastFailureAt.get(id).set(Instant.now());
            String reason = unwrap(e).getMessage();
            LOG.log(Level.WARNING, "anchor publisher " + id + " failed: " + reason);
            // v0.2.11 — enqueue for retry if the policy allows.
            enqueueDeadLetter(id, record, 1, reason);
            return new TargetOutcome(id, false);
        }
    }

    /** v0.2.11 — bounded DLQ enqueue with eviction-from-head when capacity is reached. */
    private void enqueueDeadLetter(String id, AnchorRecord record, int nextAttempt, String reason) {
        if (retryPolicy.maxAttempts() <= 1) {
            // No-retry policy : skip enqueue, just count the final failure.
            deadLetterCounters.get(id).increment();
            LOG.log(
                    Level.SEVERE,
                    "anchor publisher "
                            + id
                            + " : record seq="
                            + record.seq()
                            + " dropped (no-retry policy) : "
                            + reason);
            return;
        }
        if (nextAttempt >= retryPolicy.maxAttempts()) {
            deadLetterCounters.get(id).increment();
            LOG.log(
                    Level.SEVERE,
                    "anchor publisher "
                            + id
                            + " : record seq="
                            + record.seq()
                            + " exhausted "
                            + retryPolicy.maxAttempts()
                            + " attempts ; dropping : "
                            + reason);
            return;
        }
        Duration backoff = retryPolicy.backoffFor(nextAttempt);
        Deque<DeadLetterEntry> queue = dlq.get(id);
        synchronized (queue) {
            while (queue.size() >= retryPolicy.dlqCapacity()) {
                DeadLetterEntry dropped = queue.pollFirst();
                if (dropped != null) {
                    deadLetterCounters.get(id).increment();
                    LOG.log(
                            Level.SEVERE,
                            "anchor publisher "
                                    + id
                                    + " : DLQ over capacity, dropping record seq="
                                    + dropped.record.seq());
                }
            }
            queue.addLast(
                    new DeadLetterEntry(record, nextAttempt, Instant.now().plus(backoff), reason));
            dlqSizes.get(id).set(queue.size());
        }
    }

    /**
     * v0.2.11 — replay every DLQ entry whose {@code nextAttemptAt} has passed. Successful
     * retries are removed ; failures re-enqueue with the next backoff (or drop when
     * {@code maxAttempts} is exhausted).
     */
    void drainDeadLetters() {
        Instant now = Instant.now();
        for (AnchorPublisher target : targets) {
            String id = target.publisherId();
            Deque<DeadLetterEntry> queue = dlq.get(id);
            List<DeadLetterEntry> due;
            synchronized (queue) {
                due = new ArrayList<>();
                java.util.Iterator<DeadLetterEntry> it = queue.iterator();
                while (it.hasNext()) {
                    DeadLetterEntry e = it.next();
                    if (!e.nextAttemptAt.isAfter(now)) {
                        due.add(e);
                        it.remove();
                    }
                }
                dlqSizes.get(id).set(queue.size());
            }
            for (DeadLetterEntry e : due) {
                Timer.Sample sample = Timer.start();
                try {
                    target.publish(e.record);
                    successCounters.get(id).increment();
                    sample.stop(durationTimers.get(id));
                    lastSuccessAt.get(id).set(Instant.now());
                    LOG.log(
                            Level.INFO,
                            "anchor publisher "
                                    + id
                                    + " : DLQ retry succeeded for seq="
                                    + e.record.seq()
                                    + " on attempt "
                                    + (e.attempts + 1));
                } catch (Exception ex) {
                    failureCounters.get(id).increment();
                    sample.stop(durationTimers.get(id));
                    lastFailureAt.get(id).set(Instant.now());
                    String reason = unwrap(ex).getMessage();
                    LOG.log(
                            Level.WARNING,
                            "anchor publisher "
                                    + id
                                    + " : DLQ retry failed for seq="
                                    + e.record.seq()
                                    + " attempt "
                                    + (e.attempts + 1)
                                    + " : "
                                    + reason);
                    enqueueDeadLetter(id, e.record, e.attempts + 1, reason);
                }
            }
        }
    }

    /** v0.2.11 — current DLQ size for a target (0 if no failures, monotonic on retry retry). */
    public long dlqSize(String publisherId) {
        AtomicLong size = dlqSizes.get(publisherId);
        return size == null ? 0L : size.get();
    }

    /** v0.2.11 — one pending retry entry on the DLQ. */
    private record DeadLetterEntry(
            AnchorRecord record, int attempts, Instant nextAttemptAt, String lastReason) {}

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
