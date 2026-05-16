/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.session;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import com.carvetrace.protocol.event.CarveEvent;
import com.carvetrace.protocol.event.EventHash;
import com.carvetrace.protocol.producer.WriteResult;
import com.carvetrace.sdk.chain.ProducerContext;
import com.carvetrace.protocol.content.ContentRef;
import com.carvetrace.sdk.pro.producer.EventProducer;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.spec.ECGenParameterSpec;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class CarveSessionReplayTest {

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
    void session_bracket_visible_on_replay() throws Exception {
        Ctx ctx = new Ctx(generateKey());
        EventProducer producer = EventProducer.wrap(ctx);

        EventHash sessionStart;
        try (CarveSession session = CarveSession.start(producer, "batch-A", Map.of())) {
            sessionStart = session.startHash();
            // Inside the session, write inference events that reference start
            producer.write().payload("inference-1".getBytes()).intendedAfter(sessionStart).send();
            producer.write().payload("inference-2".getBytes()).intendedAfter(sessionStart).send();
            producer.write().payload("inference-3".getBytes()).intendedAfter(sessionStart).send();
        }
        // After close, chain has: started, 3 inferences, ended = 5 events
        assertEquals(5, ctx.events.size());

        // Replay: verify the session bracket structure
        Iterator<CarveEvent> replay = ctx.events();
        CarveEvent started = replay.next();
        assertTrue(new String(started.payload()).contains("session_id=batch-A"));

        // 3 inferences in the middle, each references session_start
        for (int i = 0; i < 3; i++) {
            CarveEvent inf = replay.next();
            assertEquals(List.of(sessionStart), inf.intendedAfter(),
                    "inference event " + i + " references session start");
        }

        // Closing event
        CarveEvent ended = replay.next();
        assertTrue(new String(ended.payload()).contains("reason=NORMAL"));
        assertEquals(List.of(sessionStart), ended.intendedAfter(),
                "session_ended references session_start");
    }
}
