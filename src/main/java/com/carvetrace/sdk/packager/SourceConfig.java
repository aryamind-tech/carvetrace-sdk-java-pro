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

/**
 * Marker for the {@link EventSource} configuration shape. Concrete shape varies by adapter (Kafka
 * brokers + topic + group id, Postgres CDC slot name, etc.). Each adapter ships its own {@link
 * SourceConfig} subtype and parses the YAML {@code input:} block via its {@link
 * EventSourceFactory#parseConfig}.
 */
public interface SourceConfig {

    /**
     * Source type identifier matching the YAML {@code input.type} field ({@code "kafka"}, {@code
     * "postgres-cdc"}, ...).
     */
    String type();
}
