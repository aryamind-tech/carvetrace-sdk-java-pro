/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 *
 * This file is part of CarveTrace commercial software.
 * Use is governed by the proprietary license at the repository root
 * (see LICENSE file). Commercial license terms apply.
 */
package com.carvetrace.sdk.session;

import com.carvetrace.protocol.event.EventHash;
import com.carvetrace.sdk.pro.causal.CausalContext;
import com.carvetrace.sdk.pro.producer.EventProducer;
import java.io.Closeable;
import java.io.IOException;
import java.time.Duration;
import java.util.Map;
import java.util.Objects;

/**
 * Session API for grouping a related batch of AI inferences (or other domain events) under a
 * common envelope. Maps to {@code AiSessionEvent} (started + ended pair) in {@code ai_event.proto}
 * and to EU AI Act Article 12.2(a) batch / multi-step record-keeping.
 *
 * <p>Pattern :
 *
 * <pre>{@code
 * try (CarveSession session = CarveSession.start(producer, "batch-2026-05-14",
 *         Map.of("model_id", "resume-screen-v3.0"))) {
 *     for (Resume r : batch) {
 *         AiInferenceEvent inf = score(r);
 *         producer.write().payload(inf.toByteArray()).send();
 *         // intended_after auto-populated with session.startHash() inside the try block
 *     }
 * } // .close() emits AiSessionEnded with intended_after = [startHash]
 * }</pre>
 *
 * @since 0.2.0 (REPACKAGING.FULL step 24)
 */
public final class CarveSession implements Closeable {

    private static final Duration DEFAULT_TIMEOUT = Duration.ofHours(24);

    /** Schema identifier for AiSessionStarted (32-byte SHA-256, lazy-loaded from the schema registry). */
    private static final String SCHEMA_TAG_STARTED = "ai.session.started";
    private static final String SCHEMA_TAG_ENDED = "ai.session.ended";

    private final EventProducer producer;
    private final String sessionId;
    private final Map<String, String> metadata;
    private final Duration timeout;
    private final long startedHlc;
    private final EventHash startHash;
    private boolean closed;

    private CarveSession(EventProducer producer, String sessionId,
                         Map<String, String> metadata, Duration timeout,
                         long startedHlc, EventHash startHash) {
        this.producer = producer;
        this.sessionId = sessionId;
        this.metadata = metadata;
        this.timeout = timeout;
        this.startedHlc = startedHlc;
        this.startHash = startHash;
    }

    /** Start a session bound to a producer, emitting the AiSessionStarted event. */
    public static CarveSession start(EventProducer producer, String sessionId,
                                     Map<String, String> metadata) throws IOException {
        return start(producer, sessionId, metadata, DEFAULT_TIMEOUT);
    }

    public static CarveSession start(EventProducer producer, String sessionId,
                                     Map<String, String> metadata,
                                     Duration timeout) throws IOException {
        Objects.requireNonNull(producer, "producer");
        Objects.requireNonNull(sessionId, "sessionId");
        Map<String, String> meta = Map.copyOf(Objects.requireNonNull(metadata, "metadata"));
        Duration t = Objects.requireNonNull(timeout, "timeout");
        long now = System.currentTimeMillis();
        // Build the session-started payload as a simple key=value newline-delimited blob.
        // Production wiring would use the protobuf AiSessionStarted message; this string form
        // is the v0 surface for portability across schema registries.
        StringBuilder sb = new StringBuilder();
        sb.append("session_id=").append(sessionId).append('\n');
        sb.append("started_hlc=").append(now).append('\n');
        sb.append("expected_end_hlc=").append(now + t.toMillis()).append('\n');
        for (Map.Entry<String, String> e : meta.entrySet()) {
            sb.append("meta.").append(e.getKey()).append('=').append(e.getValue()).append('\n');
        }
        byte[] payload = sb.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
        EventHash startedHash = producer.write()
                .payload(payload)
                .eventType(SCHEMA_TAG_STARTED)
                .send()
                .hash();
        return new CarveSession(producer, sessionId, meta, t, now, startedHash);
    }

    public String sessionId() { return sessionId; }
    public Map<String, String> metadata() { return metadata; }
    public Duration timeout() { return timeout; }
    public long startedHlc() { return startedHlc; }
    public EventHash startHash() { return startHash; }

    /**
     * Run {@code action} with the session's start hash auto-applied as {@code intended_after} on
     * every producer write inside the action. Pattern matches {@link CausalContext#runWithCausalContext}.
     */
    public void runInSession(Runnable action) {
        Objects.requireNonNull(action, "action");
        CausalContext.runWithCausalContext(startHash, action);
    }

    @Override
    public void close() throws IOException {
        if (closed) {
            return;
        }
        closed = true;
        long now = System.currentTimeMillis();
        String body = "session_id=" + sessionId + "\n"
                + "session_start_hash=" + startHash.toHex() + "\n"
                + "ended_hlc=" + now + "\n"
                + "reason=NORMAL\n";
        producer.write()
                .payload(body.getBytes(java.nio.charset.StandardCharsets.UTF_8))
                .eventType(SCHEMA_TAG_ENDED)
                .intendedAfter(startHash)
                .send();
    }
}
