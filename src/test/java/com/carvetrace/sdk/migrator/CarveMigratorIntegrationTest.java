/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.migrator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import com.carvetrace.protocol.event.CarveEvent;
import com.carvetrace.protocol.event.EventHash;
import com.carvetrace.protocol.producer.WriteResult;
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
import org.junit.jupiter.api.Test;

class CarveMigratorIntegrationTest {

    static final class FixedSource implements EventSource {
        private final List<RawRecord> records;
        FixedSource(List<RawRecord> records) { this.records = records; }
        @Override public String sourceId() { return "fixed"; }
        @Override public boolean supportsLive() { return false; }
        @Override public boolean supportsBatch() { return true; }
        @Override public Iterator<RawRecord> poll(Duration timeout) { throw new UnsupportedOperationException(); }
        @Override public Iterator<RawRecord> iterator() { return records.iterator(); }
        @Override public void close() {}
    }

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

    @Test
    void migrator_drains_source_and_chains_all_records() throws Exception {
        KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
        g.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair kp = g.generateKeyPair();
        InMemoryCtx ctx = new InMemoryCtx(kp);
        EventProducer producer = EventProducer.wrap(ctx);

        List<EventSource.RawRecord> rows = List.of(
                new EventSource.RawRecord("row1".getBytes(), "1", "payment", 1L),
                new EventSource.RawRecord("row2".getBytes(), "2", "payment", 2L),
                new EventSource.RawRecord("row3".getBytes(), "3", "payment", 3L),
                new EventSource.RawRecord("row4".getBytes(), "4", "payment", 4L),
                new EventSource.RawRecord("row5".getBytes(), "5", "payment", 5L));

        CarveMigrator m = new CarveMigrator(new FixedSource(rows), producer);
        CarveMigrator.MigrationResult result = m.run();

        assertEquals(5L, result.recordCount());
        assertEquals(5, ctx.events.size());
        assertEquals(ctx.events.get(4).hash(), result.chainHead());
    }

    @Test
    void migrator_handles_empty_source() throws Exception {
        KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
        g.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair kp = g.generateKeyPair();
        InMemoryCtx ctx = new InMemoryCtx(kp);
        EventProducer producer = EventProducer.wrap(ctx);

        CarveMigrator m = new CarveMigrator(new FixedSource(List.of()), producer);
        CarveMigrator.MigrationResult result = m.run();

        assertEquals(0L, result.recordCount());
        assertNull(result.chainHead());
    }
}
