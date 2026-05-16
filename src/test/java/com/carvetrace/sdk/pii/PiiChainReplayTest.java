/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.pii;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import com.carvetrace.protocol.event.CarveEvent;
import com.carvetrace.protocol.event.EventHash;
import com.carvetrace.protocol.producer.WriteResult;
import com.carvetrace.sdk.chain.ProducerContext;
import com.carvetrace.protocol.content.ContentRef;
import com.carvetrace.sdk.pii.runtime.PiiAwareWrite;
import com.carvetrace.sdk.pro.producer.EventProducer;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.spec.ECGenParameterSpec;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class PiiChainReplayTest {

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

    static class HiringDecision {
        String roleId;
        @PII("candidate_id") String candidateId;
        @PII("email") String email;
        String decision;
        String reasoning;
        HiringDecision(String role, String cand, String em, String dec, String reason) {
            this.roleId = role; this.candidateId = cand; this.email = em;
            this.decision = dec; this.reasoning = reason;
        }
        @Override public String toString() {
            return "role=" + roleId + ",candidate=" + candidateId + ",email=" + email
                    + ",decision=" + decision + ",reasoning=" + reasoning;
        }
    }

    private KeyPair generateKey() throws Exception {
        KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
        g.initialize(new ECGenParameterSpec("secp256r1"));
        return g.generateKeyPair();
    }

    private Pseudonymizer p() {
        byte[] key = "0123456789abcdef0123456789abcdef".getBytes();
        return new HmacPseudonymizer(new EnvPseudonymKeyStore("k", Map.of(
                "CARVETRACE_PII_KEY_K", Base64.getEncoder().encodeToString(key))));
    }

    @Test
    void no_raw_pii_in_replayed_chain() throws Exception {
        Ctx ctx = new Ctx(generateKey());
        EventProducer producer = EventProducer.wrap(ctx);
        PiiAwareWrite piiWrite = new PiiAwareWrite(p());

        // Hiring AI processes 10 candidates with @PII fields
        for (int i = 0; i < 10; i++) {
            HiringDecision d = new HiringDecision(
                    "engineer-senior",
                    "candidate-" + i + "-NATIONAL_ID_12345",
                    "candidate" + i + "@example.com",
                    i % 2 == 0 ? "ADVANCE" : "REJECT",
                    "Score: " + (0.5 + i * 0.05));
            producer.write().piiPayload(d, piiWrite).eventType("hr.screening").send();
        }

        // Replay: NO raw PII should appear in ANY event payload
        assertEquals(10, ctx.events.size());
        for (CarveEvent ev : ctx.events) {
            String payload = new String(ev.payload());
            // Negative assertions: raw PII MUST NOT be on chain
            assertFalse(payload.contains("NATIONAL_ID_12345"),
                    "raw national ID must not leak to chain");
            for (int i = 0; i < 10; i++) {
                assertFalse(payload.contains("candidate" + i + "@example.com"),
                        "raw email " + i + " must not leak to chain");
            }
            // Positive assertions: pseudonyms ARE on chain (with category prefix)
            assertTrue(payload.contains("candidate_id:"), "candidate pseudonym present");
            assertTrue(payload.contains("email:"), "email pseudonym present");
            // Non-PII fields preserved
            assertTrue(payload.contains("role=engineer-senior"));
        }
    }

    @Test
    void same_candidate_across_events_same_pseudonym() throws Exception {
        Ctx ctx = new Ctx(generateKey());
        EventProducer producer = EventProducer.wrap(ctx);
        PiiAwareWrite piiWrite = new PiiAwareWrite(p());

        // Two events about the SAME candidate
        HiringDecision d1 = new HiringDecision("e", "cand-A", "a@x.com", "ADVANCE", "phone-screen");
        HiringDecision d2 = new HiringDecision("e", "cand-A", "a@x.com", "ADVANCE", "tech-interview");
        producer.write().piiPayload(d1, piiWrite).send();
        producer.write().piiPayload(d2, piiWrite).send();

        // On replay, both events should carry the SAME candidate pseudonym
        String p1 = new String(ctx.events.get(0).payload());
        String p2 = new String(ctx.events.get(1).payload());
        // Extract candidate field from each payload
        String cand1 = p1.replaceFirst(".*candidate=([^,]+).*", "$1");
        String cand2 = p2.replaceFirst(".*candidate=([^,]+).*", "$1");
        assertEquals(cand1, cand2, "deterministic pseudonymization across replays of same subject");
    }
}
