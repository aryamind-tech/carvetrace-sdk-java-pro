/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.bridge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import com.carvetrace.protocol.event.CarveEvent;
import com.carvetrace.protocol.event.EventHash;
import com.carvetrace.protocol.producer.WriteResult;
import com.carvetrace.sdk.adapter.EventSink;
import com.carvetrace.sdk.adapter.EventSource;
import com.carvetrace.sdk.chain.ProducerContext;
import com.carvetrace.protocol.content.ContentRef;
import com.carvetrace.sdk.pro.producer.EventProducer;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.spec.ECGenParameterSpec;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class CarveBridgeIntegrationTest {

    /** Live-mode source that emits a fixed sequence of records then returns empty forever. */
    static final class StubSource implements EventSource {
        private final List<RawRecord> queued;
        private final AtomicInteger emitted = new AtomicInteger();
        private boolean closed = false;
        StubSource(List<RawRecord> queued) { this.queued = queued; }
        @Override public String sourceId() { return "stub-source"; }
        @Override public boolean supportsLive() { return true; }
        @Override public boolean supportsBatch() { return false; }
        @Override public Iterator<RawRecord> poll(Duration timeout) {
            int i = emitted.getAndIncrement();
            if (i < queued.size()) return List.of(queued.get(i)).iterator();
            return List.<RawRecord>of().iterator();
        }
        @Override public Iterator<RawRecord> iterator() { throw new UnsupportedOperationException(); }
        @Override public void close() { closed = true; }
    }

    /** In-memory producer context for testing the bridge's signing path. */
    static final class InMemoryCtx implements ProducerContext {
        final List<CarveEvent> events = new ArrayList<>();
        EventHash head = EventHash.GENESIS;
        long seq = 0, hlc = 0;
        final KeyPair kp;
        InMemoryCtx(KeyPair kp) { this.kp = kp; }
        @Override public String producerId() { return "test"; }
        @Override public int shardId() { return 0; }
        @Override public EventHash currentHead() { return head; }
        @Override public byte[] producerKeyFingerprint() { return new byte[32]; }
        @Override public KeyPair keyPair() { return kp; }
        @Override public synchronized WriteResult writeEvent(byte[] payload, byte[] schemaHash, List<EventHash> intendedAfter) {
            byte[] sh = schemaHash == null ? new byte[32] : schemaHash;
            hlc++; seq++;
            byte[] hashBytes = new byte[32];
            for (int i = 0; i < 8; i++) hashBytes[i] = (byte) (seq >>> ((7 - i) * 8));
            EventHash h = new EventHash(hashBytes);
            CarveEvent e = new CarveEvent(h, head, hlc, sh, new byte[32], payload, new byte[64],
                    intendedAfter == null ? List.of() : intendedAfter);
            events.add(e);
            head = h;
            return new WriteResult.Written(e);
        }
        @Override public WriteResult writeEvent(byte[] payload, String eventType, byte[] schemaHash, List<EventHash> intendedAfter) {
            return writeEvent(payload, schemaHash, intendedAfter);
        }
        @Override public WriteResult writeRefEvent(ContentRef ref, byte[] schemaHash, List<EventHash> intendedAfter) {
            return writeEvent(ref.toString().getBytes(), schemaHash, intendedAfter);
        }
        @Override public Iterator<CarveEvent> events() { return events.iterator(); }
        @Override public void close() {}
    }

    /** Sink that doesn't matter for v0 — the bridge writes via the producer's chain. */
    static final class NoOpSink implements EventSink {
        @Override public String sinkId() { return "noop"; }
        @Override public void write(CarveEvent event) {}
        @Override public void flush() {}
        @Override public void close() {}
    }

    @Test
    void bridge_consumes_and_signs_records() throws Exception {
        KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
        g.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair kp = g.generateKeyPair();
        InMemoryCtx ctx = new InMemoryCtx(kp);
        EventProducer producer = EventProducer.wrap(ctx);

        List<EventSource.RawRecord> records = List.of(
                new EventSource.RawRecord("a".getBytes(), "off-1", "type-a", 1L),
                new EventSource.RawRecord("b".getBytes(), "off-2", "type-b", 2L),
                new EventSource.RawRecord("c".getBytes(), "off-3", "type-c", 3L));
        StubSource source = new StubSource(records);
        NoOpSink sink = new NoOpSink();

        try (CarveBridge bridge = new CarveBridge(source, sink, producer, Duration.ofMillis(100))) {
            bridge.start();
            // Wait for the bridge worker to drain all 3 records
            long deadline = System.currentTimeMillis() + 5000;
            while (bridge.recordsConsumed() < 3 && System.currentTimeMillis() < deadline) {
                Thread.sleep(50);
            }
            bridge.stop(Duration.ofSeconds(2));
        }

        assertEquals(3, ctx.events.size(), "all 3 records signed + chained");
        assertEquals(EventHash.GENESIS, ctx.events.get(0).parentHash());
        assertEquals(ctx.events.get(0).hash(), ctx.events.get(1).parentHash());
        assertEquals(ctx.events.get(1).hash(), ctx.events.get(2).parentHash());
    }
}
