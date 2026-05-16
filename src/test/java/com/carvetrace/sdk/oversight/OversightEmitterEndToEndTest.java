/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.oversight;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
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
import org.junit.jupiter.api.Test;

class OversightEmitterEndToEndTest {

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
    void emit_writes_oversight_event_with_intended_after_to_inference() throws Exception {
        Ctx ctx = new Ctx(generateKey());
        EventProducer producer = EventProducer.wrap(ctx);
        OversightEmitter emitter = new OversightEmitter(producer);

        // Simulate an inference event hash
        EventHash inferenceHash = new EventHash(new byte[32]);
        // emit an APPROVE oversight
        EventHash oversightHash = emitter.emit(
                inferenceHash,
                "reviewer-pseudonym-abc",
                "APPROVE",
                "",
                "Confirmed model decision",
                new byte[32],
                new byte[64]);
        assertNotNull(oversightHash);
        assertEquals(1, ctx.events.size());
        CarveEvent ev = ctx.events.get(0);
        assertEquals(List.of(inferenceHash), ev.intendedAfter(),
                "oversight event references inference via intended_after");
        String payload = new String(ev.payload());
        assertTrue(payload.contains("action=APPROVE"));
        assertTrue(payload.contains("reviewer_id=reviewer-pseudonym-abc"));
        assertTrue(payload.contains("inference_event_hash="));
    }

    @Test
    void emit_override_includes_override_decision() throws Exception {
        Ctx ctx = new Ctx(generateKey());
        EventProducer producer = EventProducer.wrap(ctx);
        OversightEmitter emitter = new OversightEmitter(producer);
        emitter.emit(
                new EventHash(new byte[32]),
                "reviewer",
                "OVERRIDE",
                "ESCALATE_TO_HUMAN",
                "Model confidence too low",
                new byte[32],
                new byte[64]);
        String payload = new String(ctx.events.get(0).payload());
        assertTrue(payload.contains("override_decision=ESCALATE_TO_HUMAN"));
    }

    @Test
    void emit_skips_empty_override_decision_for_approve() throws Exception {
        Ctx ctx = new Ctx(generateKey());
        EventProducer producer = EventProducer.wrap(ctx);
        OversightEmitter emitter = new OversightEmitter(producer);
        emitter.emit(
                new EventHash(new byte[32]),
                "r", "APPROVE", "", "ok", new byte[32], new byte[64]);
        String payload = new String(ctx.events.get(0).payload());
        assertFalse(payload.contains("override_decision="),
                "empty override_decision omitted from payload");
    }
}
