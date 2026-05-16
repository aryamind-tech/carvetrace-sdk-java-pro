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

import java.io.IOException;

/**
 * Destination for {@code .ctp} files produced by Carvetrace Witness.
 *
 * <p>Implementations write {@code .ctp} files to a configured destination — local filesystem, S3,
 * GCS, Azure Blob, NFS, etc. The destination is chosen at RUNTIME via configuration, not at build
 * time. Every Witness Docker image bundles all production-ready output implementations.
 *
 * <p>Implementations register via Java's {@link java.util.ServiceLoader} with a {@link
 * CarvePackagerWriterFactory} entry under {@code
 * META-INF/services/com.carvetrace.sdk.packager.CarvePackagerWriterFactory}. Unlike {@link EventSource} (where
 * each Docker image has exactly one), multiple {@link CarvePackagerWriter} implementations CAN coexist in
 * the classpath; the configured {@code output.type} field selects which one is instantiated.
 *
 * <p>Real method set lands in week-6 sub-prompt 06.02b.
 */
public interface CarvePackagerWriter extends AutoCloseable {

    /**
     * Write a complete {@code .ctp} file to the destination atomically.
     *
     * <p>If the write fails partway through, the destination MUST contain either the complete file
     * or no file at all — never a partial file.
     *
     * @param key destination key (filename, object key, etc.)
     * @param owpBytes serialised {@code .ctp} content
     * @throws IOException if the write fails
     */
    void write(String key, byte[] owpBytes) throws IOException;

    @Override
    void close() throws IOException;
}
