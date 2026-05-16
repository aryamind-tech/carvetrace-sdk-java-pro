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
package com.carvetrace.sdk.pro.consumer;

import com.carvetrace.protocol.event.CarveEvent;

/**
 * What to do with a buffered event whose TTL elapsed before all its declared predecessors arrived
 * (D44.2 / 09.08). Separated from the {@link ReorderBuffer} interface so the caching mechanism
 * (Caffeine, in-memory unbounded, custom) and the eviction policy (anomaly-emitting, silent
 * deliver, drop-and-log) vary independently.
 *
 * <p>v0.1.0 default: {@link AnomalyEmittingEvictionPolicy}.
 */
@FunctionalInterface
public interface BufferEvictionPolicy {

    /**
     * Called once per expired event. The implementation decides whether to deliver the event
     * (with or without an anomaly marker) or drop it; the returned {@link EvictionResult}
     * describes the action taken. The caller — typically the {@link ReorderBuffer} during
     * {@link ReorderBuffer#evictExpired()} or a consumer dispatcher — drives delivery based on
     * the result.
     */
    EvictionResult onTimeout(CarveEvent event);
}
