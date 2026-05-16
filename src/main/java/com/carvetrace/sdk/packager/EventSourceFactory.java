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

import java.util.Map;

/**
 * SPI for adapter discovery. Each adapter module in {@code carvetrace-adapters} registers a factory via
 * {@code META-INF/services/com.carvetrace.sdk.packager.EventSourceFactory}.
 *
 * <p>Multi-flavor distribution: each Docker image contains exactly one factory because exactly one
 * adapter is included via the Maven build profile. {@code WitnessServerApplication} expects to find
 * one factory and fails fast if zero or more than one are found in the classpath at startup.
 */
public interface EventSourceFactory {

    /** Source type identifier matching the YAML {@code input.type} field. */
    String typeId();

    /**
     * Parse the raw YAML map under {@code input:} into a strongly-typed {@link SourceConfig}. Each
     * adapter knows its own field shape; the YAML loader delegates here so witness-server stays
     * adapter-agnostic.
     *
     * @throws IllegalArgumentException if required fields are missing or malformed.
     */
    SourceConfig parseConfig(Map<String, Object> raw);

    /** Create an {@link EventSource} from configuration. */
    EventSource create(SourceConfig config);
}
