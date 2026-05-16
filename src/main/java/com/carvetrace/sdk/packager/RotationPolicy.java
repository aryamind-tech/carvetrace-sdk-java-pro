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
package com.carvetrace.sdk.packager;

import java.time.Duration;

/**
 * When the {@link CarvePackager} should close the current rotation window and emit a {@code .ctp}
 * file. The pipeline rotates whenever ANY of the bounds is reached; a {@code null} interval, {@code
 * 0} count, or {@code 0} size disables that bound.
 *
 * @param interval close the window after this much wall-clock time has elapsed since the first
 *     event in the buffer; {@code null} disables time-based rotation.
 * @param maxEventCount close the window once this many events accumulate; {@code 0} disables
 *     count-based rotation.
 * @param maxSizeBytes close the window once the buffered payload-bytes reach this size; {@code 0}
 *     disables size-based rotation. The pipeline tracks payload bytes only — proto/cbor framing is
 *     excluded so the threshold is conservative.
 */
public record RotationPolicy(Duration interval, long maxEventCount, long maxSizeBytes) {

    public RotationPolicy {
        if (maxEventCount < 0) {
            throw new IllegalArgumentException("maxEventCount must be >= 0");
        }
        if (maxSizeBytes < 0) {
            throw new IllegalArgumentException("maxSizeBytes must be >= 0");
        }
        if (interval == null && maxEventCount == 0 && maxSizeBytes == 0) {
            throw new IllegalArgumentException(
                    "RotationPolicy must have at least one bound active");
        }
    }

    /** Hourly rotation, no count or size cap. */
    public static RotationPolicy hourly() {
        return new RotationPolicy(Duration.ofHours(1), 0, 0);
    }

    /** Rotate every {@code n} events, no time or size cap. */
    public static RotationPolicy byCount(long n) {
        if (n <= 0) {
            throw new IllegalArgumentException("byCount n must be positive");
        }
        return new RotationPolicy(null, n, 0);
    }

    /**
     * Convenience for tests: rotate after a short interval AND a small event count, whichever comes
     * first.
     */
    public static RotationPolicy of(Duration interval, long count, long sizeBytes) {
        return new RotationPolicy(interval, count, sizeBytes);
    }

    public boolean hasInterval() {
        return interval != null;
    }

    public boolean hasCountBound() {
        return maxEventCount > 0;
    }

    public boolean hasSizeBound() {
        return maxSizeBytes > 0;
    }
}
