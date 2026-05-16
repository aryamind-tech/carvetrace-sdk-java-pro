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

import java.util.function.Consumer;

/**
 * Source of raw events for Carvetrace Witness. Implementations adapt external INPUT systems (Kafka,
 * Postgres CDC, webhooks, files) to a stream of {@link RawEvent} instances that the proof pipeline
 * can sign and chain.
 *
 * <p>Concrete implementations live in {@code carvetrace-adapters}. Each implementation registers a {@link
 * EventSourceFactory} via Java's {@link java.util.ServiceLoader} mechanism under {@code
 * META-INF/services/com.carvetrace.sdk.packager.EventSourceFactory}.
 *
 * <p>Per the Option B distribution model ({@code SPEC_DECISIONS.md} D25 / D31), the Witness Docker
 * image is built with exactly one adapter flavor at build time. {@code WitnessServerApplication}
 * fails fast if zero or more than one factory is found in the classpath at startup.
 *
 * <h2>Lifecycle</h2>
 *
 * <ol>
 *   <li>The factory creates the source from a {@link SourceConfig}.
 *   <li>The pipeline calls {@link #start} with its event-handling callback. The call blocks for the
 *       lifetime of the source — implementations poll their upstream and invoke {@code
 *       callback.accept(...)} per event, returning only when {@link #close} is called.
 *   <li>{@link #close} stops the polling loop and releases upstream resources.
 * </ol>
 *
 * <p>Sources that track external offsets (Kafka, CDC) implement {@link OffsetCommittable} so the
 * pipeline can advance the offset only after a {@code .ctp} file is durably written.
 */
public interface EventSource extends AutoCloseable {

    /**
     * Begin polling the upstream source. Blocks for the lifetime of the source; each event is
     * handed to {@code callback}. Returns when {@link #close} is invoked or when the upstream
     * signals end-of-stream.
     *
     * <p>The callback is invoked sequentially on the polling thread; implementations MUST NOT
     * invoke it concurrently. The pipeline relies on this to keep {@code CarvePackager.onEvent}
     * single-writer-per-instance.
     */
    void start(Consumer<RawEvent> callback);

    @Override
    void close();
}
