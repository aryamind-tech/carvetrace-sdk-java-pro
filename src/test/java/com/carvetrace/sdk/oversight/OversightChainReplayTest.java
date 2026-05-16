/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.oversight;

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
import org.junit.jupiter.api.Test;

class OversightChainReplayTest {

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
    void inference_then_oversight_replay_shows_causal_link() throws Exception {
        Ctx ctx = new Ctx(generateKey());
        EventProducer producer = EventProducer.wrap(ctx);
        OversightEmitter emitter = new OversightEmitter(producer);

        // Step 1: write an inference
        CarveEvent inference = producer.write()
                .payload("decision: APPROVED, confidence: 0.94".getBytes())
                .eventType("ai.inference")
                .send();

        // Step 2: human reviewer emits oversight referencing the inference
        emitter.emit(
                inference.hash(),
                "radiologist-pseudonym",
                "APPROVE",
                "",
                "Confirmed pneumothorax via chest X-ray review",
                new byte[32],
                new byte[64]);

        // Replay: 2 events, oversight points back at inference
        assertEquals(2, ctx.events.size());
        CarveEvent inf = ctx.events.get(0);
        CarveEvent ovr = ctx.events.get(1);

        // The oversight event's intended_after MUST be [inference.hash()]
        assertEquals(List.of(inf.hash()), ovr.intendedAfter(),
                "oversight cryptographically references inference via intended_after");
        // The oversight payload encodes the inference event hash directly too
        String ovrPayload = new String(ovr.payload());
        assertTrue(ovrPayload.contains("inference_event_hash=" + inf.hash().toHex()),
                "oversight payload contains hex-encoded inference hash for verifier ergonomics");

        // Chain integrity: inference's parent is GENESIS, oversight's parent is inference
        assertEquals(EventHash.GENESIS, inf.parentHash());
        assertEquals(inf.hash(), ovr.parentHash());
    }

    @Test
    void multiple_oversights_for_same_inference() throws Exception {
        Ctx ctx = new Ctx(generateKey());
        EventProducer producer = EventProducer.wrap(ctx);
        OversightEmitter emitter = new OversightEmitter(producer);

        // 1 inference + 3 different reviewers
        CarveEvent inference = producer.write()
                .payload("decision: ESCALATE".getBytes()).send();
        emitter.emit(inference.hash(), "reviewer-1", "APPROVE", "", "agreed", new byte[32], new byte[64]);
        emitter.emit(inference.hash(), "reviewer-2", "OVERRIDE", "REJECT", "disagreed", new byte[32], new byte[64]);
        emitter.emit(inference.hash(), "reviewer-3", "ESCALATE", "", "needs more review", new byte[32], new byte[64]);

        // 4 events total. All 3 oversights reference the same inference hash
        assertEquals(4, ctx.events.size());
        for (int i = 1; i <= 3; i++) {
            assertEquals(List.of(inference.hash()), ctx.events.get(i).intendedAfter(),
                    "oversight " + i + " references the inference");
        }
    }
}
