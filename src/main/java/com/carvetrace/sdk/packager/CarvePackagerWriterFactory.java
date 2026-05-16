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
 * SPI for {@link CarvePackagerWriter} discovery. Each output destination implementation registers a factory
 * via {@code META-INF/services/com.carvetrace.sdk.packager.CarvePackagerWriterFactory}.
 *
 * <p>Witness-server uses {@link java.util.ServiceLoader} at startup to find ALL factories in the
 * classpath (unlike {@link EventSourceFactory} which expects exactly one). The configured {@code
 * output.type} field then selects which factory is used to instantiate the active {@link
 * CarvePackagerWriter}.
 */
public interface CarvePackagerWriterFactory {

    /**
     * Output type identifier matching the YAML config field. Examples: {@code "filesystem"}, {@code
     * "s3"}, {@code "gcs"}, {@code "azure-blob"}.
     */
    String typeId();

    /**
     * Parse the raw YAML map under {@code output:} into a strongly-typed {@link OutputConfig}.
     * Mirrors {@link EventSourceFactory#parseConfig}.
     *
     * @throws IllegalArgumentException if required fields are missing or malformed.
     */
    OutputConfig parseConfig(Map<String, Object> raw);

    /** Create a {@link CarvePackagerWriter} from configuration. */
    CarvePackagerWriter create(OutputConfig config);
}
