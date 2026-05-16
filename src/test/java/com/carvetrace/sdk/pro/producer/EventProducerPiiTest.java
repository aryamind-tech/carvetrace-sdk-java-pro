/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.pro.producer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import com.carvetrace.protocol.event.CarveEvent;
import com.carvetrace.protocol.event.EventHash;
import com.carvetrace.protocol.producer.WriteResult;
import com.carvetrace.sdk.chain.ProducerContext;
import com.carvetrace.protocol.content.ContentRef;
import com.carvetrace.sdk.pii.EnvPseudonymKeyStore;
import com.carvetrace.sdk.pii.HmacPseudonymizer;
import com.carvetrace.sdk.pii.PII;
import com.carvetrace.sdk.pii.Pseudonymizer;
import com.carvetrace.sdk.pii.runtime.PiiAwareWrite;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.spec.ECGenParameterSpec;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class EventProducerPiiTest {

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
            hlc++; seq++;
            byte[] hashBytes = new byte[32];
            for (int i = 0; i < 8; i++) hashBytes[i] = (byte) (seq >>> ((7 - i) * 8));
            EventHash h = new EventHash(hashBytes);
            byte[] sh = schemaHash == null ? new byte[32] : schemaHash;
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

    static class Payment {
        @PII("customer_id") String customerId;
        String amount;
        Payment(String c, String a) { this.customerId = c; this.amount = a; }
        @Override public String toString() { return "cust=" + customerId + ",amount=" + amount; }
    }

    private Pseudonymizer pseudonymizer() {
        byte[] key = "0123456789abcdef0123456789abcdef".getBytes();
        return new HmacPseudonymizer(new EnvPseudonymKeyStore("k", Map.of(
                "CARVETRACE_PII_KEY_K", Base64.getEncoder().encodeToString(key))));
    }

    private KeyPair generateKey() throws Exception {
        KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
        g.initialize(new ECGenParameterSpec("secp256r1"));
        return g.generateKeyPair();
    }

    @Test
    void pii_payload_pseudonymizes_before_chain_write() throws Exception {
        InMemoryCtx ctx = new InMemoryCtx(generateKey());
        EventProducer producer = EventProducer.wrap(ctx);
        PiiAwareWrite piiWrite = new PiiAwareWrite(pseudonymizer());

        Payment p = new Payment("user-12345", "100.00");
        producer.write().piiPayload(p, piiWrite).send();

        assertEquals(1, ctx.events.size());
        String onChain = new String(ctx.events.get(0).payload());
        // customerId should be pseudonymized; amount untouched
        assertFalse(onChain.contains("user-12345"), "raw PII must not reach chain");
        assertTrue(onChain.contains("amount=100.00"), "non-PII fields preserved");
        assertTrue(onChain.contains("customer_id:"), "pseudonym carries category prefix");
    }

    @Test
    void pii_payload_deterministic_across_two_writes() throws Exception {
        InMemoryCtx ctx = new InMemoryCtx(generateKey());
        EventProducer producer = EventProducer.wrap(ctx);
        PiiAwareWrite piiWrite = new PiiAwareWrite(pseudonymizer());

        Payment p1 = new Payment("user-12345", "100");
        Payment p2 = new Payment("user-12345", "200");
        producer.write().piiPayload(p1, piiWrite).send();
        producer.write().piiPayload(p2, piiWrite).send();

        String first = new String(ctx.events.get(0).payload());
        String second = new String(ctx.events.get(1).payload());
        // Pseudonym for "user-12345" must be the SAME across both events (deterministic)
        String pseudo1 = first.split(",")[0];
        String pseudo2 = second.split(",")[0];
        assertEquals(pseudo1, pseudo2, "deterministic pseudonymization across writes");
    }
}
