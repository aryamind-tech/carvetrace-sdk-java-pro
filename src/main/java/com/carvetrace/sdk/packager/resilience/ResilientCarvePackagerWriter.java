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

import io.github.resilience4j.core.IntervalFunction;
import io.github.resilience4j.retry.Retry;
import io.github.resilience4j.retry.RetryConfig;
import com.carvetrace.sdk.packager.CarvePackagerWriter;
import com.carvetrace.sdk.packager.resilience.ResilienceConfig.RetryPolicy;
import java.io.IOException;
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * {@link CarvePackagerWriter} decorator that retries transient failures and enforces a per-attempt timeout
 * (D54, prompt 09.05). Wraps any concrete writer (filesystem, S3, future implementations).
 *
 * <h2>Retry semantics</h2>
 *
 * <ul>
 *   <li>{@link RetryableClassifier#isRetryable(Throwable)} decides whether each thrown exception
 *       triggers another attempt.
 *   <li>Backoff is exponential between {@link RetryPolicy#initialBackoff} and {@link
 *       RetryPolicy#maxBackoff} with {@link RetryPolicy#multiplier}.
 *   <li>{@link RetryPolicy#attemptTimeout} bounds each individual attempt; a slow attempt that hits
 *       the limit is cancelled and the failure routes through the retry budget.
 *   <li>The decorator is safe under {@link CarvePackagerWriter#write}'s atomicity contract: each write call
 *       targets a single key, and concrete writers either commit it fully or fail without leaving a
 *       partial object.
 * </ul>
 *
 * <h2>Metric counters</h2>
 *
 * <ul>
 *   <li>{@code carvetrace_witness_s3_write_retries_total} — bumped per retry attempt past the first.
 *   <li>{@code carvetrace_witness_s3_write_timeouts_total} — bumped on each per-attempt timeout.
 *   <li>{@code carvetrace_witness_s3_write_failures_total} — bumped exactly once when the retry budget is
 *       exhausted (or on a fatal classification).
 * </ul>
 *
 * <p>The counter prefix is {@code s3_write} regardless of the underlying writer because the witness
 * resilience layer was named after the dominant production target. Filesystem deployments will see
 * the same counter names — operators interpret them as "proof writer" rather than "s3
 * specifically", with the labelled metric intent matching the prompt 09.05 §6 spec table.
 */
public final class ResilientCarvePackagerWriter implements CarvePackagerWriter {

    private static final Logger LOG = LoggerFactory.getLogger(ResilientCarvePackagerWriter.class);
    private static final String COUNTER_RETRY = "carvetrace_witness_s3_write_retries_total";
    private static final String COUNTER_TIMEOUT = "carvetrace_witness_s3_write_timeouts_total";
    private static final String COUNTER_FAILURE = "carvetrace_witness_s3_write_failures_total";

    private final CarvePackagerWriter delegate;
    private final RetryPolicy policy;
    private final WitnessMetrics metrics;
    private final Retry retry;
    private final ExecutorService timeoutExecutor;

    public ResilientCarvePackagerWriter(CarvePackagerWriter delegate, RetryPolicy policy, WitnessMetrics metrics) {
        this.delegate = Objects.requireNonNull(delegate, "delegate");
        this.policy = Objects.requireNonNull(policy, "policy");
        this.metrics = metrics == null ? WitnessMetrics.noop() : metrics;
        this.retry = buildRetry(policy);
        this.timeoutExecutor =
                Executors.newCachedThreadPool(
                        r -> {
                            Thread t = new Thread(r, "witness-s3-write-timeout");
                            t.setDaemon(true);
                            return t;
                        });
        this.retry
                .getEventPublisher()
                .onRetry(
                        evt -> {
                            metrics.increment(COUNTER_RETRY);
                            LOG.warn(
                                    "CarvePackagerWriter retry #{} after {}: {}",
                                    evt.getNumberOfRetryAttempts(),
                                    evt.getWaitInterval(),
                                    evt.getLastThrowable() == null
                                            ? "<no cause>"
                                            : evt.getLastThrowable().toString());
                        });
    }

    @Override
    public void write(String key, byte[] owpBytes) throws IOException {
        Callable<Void> attempt =
                () -> {
                    runWithTimeout(() -> delegate.write(key, owpBytes));
                    return null;
                };
        try {
            Retry.decorateCallable(retry, attempt).call();
        } catch (IOException ioe) {
            metrics.increment(COUNTER_FAILURE);
            throw ioe;
        } catch (RuntimeException re) {
            metrics.increment(COUNTER_FAILURE);
            throw re;
        } catch (Exception e) {
            metrics.increment(COUNTER_FAILURE);
            throw new IOException(
                    "CarvePackagerWriter.write("
                            + key
                            + ") failed after "
                            + policy.maxAttempts()
                            + " attempt(s)",
                    e);
        }
    }

    @Override
    public void close() throws IOException {
        try {
            delegate.close();
        } finally {
            timeoutExecutor.shutdownNow();
        }
    }

    private void runWithTimeout(IoOperation op) throws Exception {
        Future<Object> future =
                timeoutExecutor.submit(
                        () -> {
                            op.run();
                            return null;
                        });
        try {
            future.get(policy.attemptTimeout().toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException te) {
            metrics.increment(COUNTER_TIMEOUT);
            future.cancel(true);
            throw new IOException(
                    "CarvePackagerWriter.write timed out after " + policy.attemptTimeout(), te);
        } catch (java.util.concurrent.ExecutionException ee) {
            // Unwrap so RetryableClassifier sees the real cause.
            Throwable cause = ee.getCause();
            if (cause instanceof IOException io) {
                throw io;
            }
            if (cause instanceof RuntimeException re) {
                throw re;
            }
            throw new IOException("CarvePackagerWriter.write failed", cause);
        }
    }

    private static Retry buildRetry(RetryPolicy policy) {
        IntervalFunction interval =
                IntervalFunction.ofExponentialBackoff(
                        policy.initialBackoff().toMillis(),
                        policy.multiplier(),
                        policy.maxBackoff().toMillis());
        RetryConfig config =
                RetryConfig.<Void>custom()
                        .maxAttempts(policy.maxAttempts())
                        .intervalFunction(interval)
                        .retryOnException(RetryableClassifier::isRetryable)
                        .build();
        return Retry.of("witness-proof-writer", config);
    }

    @FunctionalInterface
    private interface IoOperation {
        void run() throws IOException;
    }
}
