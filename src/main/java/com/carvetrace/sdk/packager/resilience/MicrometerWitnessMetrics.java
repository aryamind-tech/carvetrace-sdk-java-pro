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

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * Micrometer-backed {@link WitnessMetrics}. Registers one {@link Counter} per distinct counter name
 * on the supplied {@link MeterRegistry}; subsequent increments reuse the cached counter.
 *
 * <p>Operators wire a concrete registry (Prometheus, OTel, CloudWatch, etc.) at deployment time.
 * The witness-server module ships a {@link
 * io.micrometer.core.instrument.simple.SimpleMeterRegistry} by default; production deployments swap
 * it for the registry that matches their observability stack.
 */
public final class MicrometerWitnessMetrics implements WitnessMetrics {

    private final MeterRegistry registry;
    private final ConcurrentMap<String, Counter> counters = new ConcurrentHashMap<>();

    public MicrometerWitnessMetrics(MeterRegistry registry) {
        this.registry = Objects.requireNonNull(registry, "registry");
    }

    @Override
    public void increment(String counterName) {
        counters.computeIfAbsent(counterName, registry::counter).increment();
    }
}
