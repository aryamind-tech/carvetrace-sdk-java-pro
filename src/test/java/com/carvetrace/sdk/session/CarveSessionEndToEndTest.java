/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.session;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import com.carvetrace.protocol.event.CarveEvent;
import com.carvetrace.protocol.event.EventHash;
import com.carvetrace.protocol.producer.WriteResult;
import com.carvetrace.sdk.chain.ProducerContext;
import com.carvetrace.protocol.content.ContentRef;
import com.carvetrace.sdk.pro.producer.EventProducer;
import java.io.IOException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.spec.ECGenParameterSpec;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class CarveSessionEndToEndTest {

    static final class Ctx implements ProducerContext {
        final List<CarveEvent> events = new ArrayList<>();
        EventHash head = EventHash.GENESIS;
        long seq = 0, hlc = 0;
        final KeyPair kp;
        Ctx(KeyPair kp) { this.kp = kp; }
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

    private KeyPair generateKey() throws Exception {
        KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
        g.initialize(new ECGenParameterSpec("secp256r1"));
        return g.generateKeyPair();
    }

    @Test
    void session_emits_started_event_on_open() throws Exception {
        Ctx ctx = new Ctx(generateKey());
        EventProducer producer = EventProducer.wrap(ctx);
        try (CarveSession session = CarveSession.start(producer, "batch-1", Map.of("model", "v1"))) {
            assertNotNull(session.startHash());
            assertEquals(1, ctx.events.size(), "session_started event emitted");
            String payload = new String(ctx.events.get(0).payload());
            assertTrue(payload.contains("session_id=batch-1"));
            assertTrue(payload.contains("meta.model=v1"));
        }
    }

    @Test
    void session_close_emits_ended_event_with_intended_after() throws Exception {
        Ctx ctx = new Ctx(generateKey());
        EventProducer producer = EventProducer.wrap(ctx);
        EventHash startHash;
        try (CarveSession session = CarveSession.start(producer, "batch-2", Map.of())) {
            startHash = session.startHash();
        }
        // After try-with-resources: started + ended events
        assertEquals(2, ctx.events.size());
        CarveEvent ended = ctx.events.get(1);
        assertEquals(List.of(startHash), ended.intendedAfter(),
                "ended event references started via intended_after");
        assertTrue(new String(ended.payload()).contains("reason=NORMAL"));
    }

    @Test
    void session_close_idempotent() throws Exception {
        Ctx ctx = new Ctx(generateKey());
        EventProducer producer = EventProducer.wrap(ctx);
        CarveSession session = CarveSession.start(producer, "batch-3", Map.of());
        session.close();
        int eventsAfterFirst = ctx.events.size();
        session.close();  // second close should be no-op
        assertEquals(eventsAfterFirst, ctx.events.size(),
                "double close does not emit duplicate ended event");
    }
}
