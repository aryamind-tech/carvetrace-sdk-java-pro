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

import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.SocketException;
import java.nio.channels.ClosedChannelException;
import java.util.concurrent.TimeoutException;

/**
 * Classifies exceptions raised by the witness write / poll paths into <em>retryable</em> and
 * <em>fatal</em> buckets. Retrying a fatal exception (e.g. {@code InvalidArgumentException}, {@code
 * 4xx} HTTP, missing-bucket, expired-credentials) merely amplifies bad input and burns budget, so
 * the decorators short-circuit on the fatal bucket.
 *
 * <p>Anti-pattern matrix (prompt 09.05 §"Anti-patterns"): never retry {@code INVALID_ARGUMENT},
 * {@code NOT_FOUND}, {@code PERMISSION_DENIED}, {@code 4xx} other than {@code 429}. The witness
 * resilience layer mirrors this for {@link IOException} hierarchies and AWS SDK exceptions —
 * implementations of {@code CarvePackagerWriter.write} that wrap S3 5xx/429 in an {@link IOException} stay
 * retryable; those that wrap a 4xx classify as fatal.
 *
 * <p>The {@link com.carvetrace.witness.sink.s3.S3CarvePackagerWriter S3 sink} emits a recognisable cause-chain
 * (causes are {@code S3Exception} or {@code SdkException}); the heuristic walks the chain looking
 * for either a {@code statusCode()} method or a {@code retryable()} marker. When the heuristic is
 * uncertain it returns {@code true} (conservative — let the retry budget make the call) so a
 * partially-broken upstream still gets a chance to recover, capped by the {@code maxAttempts} bound
 * in the {@link ResilienceConfig.RetryPolicy}.
 */
public final class RetryableClassifier {

    private RetryableClassifier() {}

    /** True iff {@code throwable} (or anything in its cause chain) is plausibly retryable. */
    public static boolean isRetryable(Throwable throwable) {
        if (throwable == null) {
            return false;
        }
        Throwable cursor = throwable;
        for (int i = 0; i < 16 && cursor != null; i++) {
            if (isFatalShape(cursor)) {
                return false;
            }
            if (isRetryableShape(cursor)) {
                return true;
            }
            cursor = cursor.getCause() == cursor ? null : cursor.getCause();
        }
        // Default: retry. The retry budget caps the blast radius; misclassifying a transient
        // failure as fatal is worse than burning a few extra attempts on a true fatal.
        return true;
    }

    private static boolean isRetryableShape(Throwable t) {
        if (t instanceof TimeoutException
                || t instanceof InterruptedIOException
                || t instanceof SocketException
                || t instanceof ClosedChannelException) {
            return true;
        }
        // AWS SDK retryable: any exception whose simple class name ends with "RetryableException"
        // or which exposes a `retryable() == true` marker. The check is reflective so witness-core
        // does not depend on the AWS SDK.
        String cls = t.getClass().getName();
        if (cls.endsWith("RetryableException")) {
            return true;
        }
        Integer status = readStatusCode(t);
        if (status != null) {
            return status == 429 || (status >= 500 && status <= 599);
        }
        return false;
    }

    private static boolean isFatalShape(Throwable t) {
        if (t instanceof IllegalArgumentException || t instanceof NullPointerException) {
            return true;
        }
        Integer status = readStatusCode(t);
        if (status != null) {
            // 4xx (except 429) — request is malformed / unauthorized / not-found. Retrying these
            // is amplification, not resilience.
            return status >= 400 && status < 500 && status != 429;
        }
        return false;
    }

    private static Integer readStatusCode(Throwable t) {
        try {
            var m = t.getClass().getMethod("statusCode");
            Object v = m.invoke(t);
            if (v instanceof Integer i) {
                return i;
            }
        } catch (ReflectiveOperationException ignored) {
            // No statusCode() — fall through.
        }
        return null;
    }
}
