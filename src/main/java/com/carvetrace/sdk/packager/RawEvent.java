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

import java.util.Collections;
import java.util.Map;
import java.util.Objects;

/**
 * Raw event emitted by an {@link EventSource}, before {@link CarvePackager} stamps it with an HLC,
 * signs it, and chains it.
 *
 * @param source short identifier of the source flavor that produced this event ({@code "kafka"},
 *     {@code "postgres-cdc"}, ...).
 * @param sourcePosition opaque, source-specific cursor that uniquely identifies this event within
 *     the source. For Kafka this is {@code "topic:partition:offset"}; for CDC it's the LSN; for an
 *     S3 replay source it's {@code "objectKey:lineNumber"}. Callers must treat this as a string
 *     handle — the parsing semantics live with the source adapter.
 * @param timestamp source-side wall-clock millisecond timestamp (e.g. Kafka record {@code
 *     timestamp()}). The {@link CarvePackager} converts this to an HLC at ingest time.
 * @param key optional source-side key bytes (e.g. Kafka record key). May be empty.
 * @param payload event body bytes. Never null.
 * @param headers source-side header map, usable by the pipeline to extract Carvetrace causal context.
 *     Empty map if absent. Defensive copy enforced by the canonical constructor.
 */
public record RawEvent(
        String source,
        String sourcePosition,
        long timestamp,
        byte[] key,
        byte[] payload,
        Map<String, byte[]> headers) {

    public RawEvent {
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(sourcePosition, "sourcePosition");
        Objects.requireNonNull(payload, "payload");
        if (key == null) {
            key = new byte[0];
        }
        headers = headers == null ? Collections.emptyMap() : Map.copyOf(headers);
    }
}
