/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import com.carvetrace.protocol.event.CarveEvent;
import com.carvetrace.protocol.event.EventHash;
import com.carvetrace.protocol.producer.WriteResult;
import com.carvetrace.sdk.chain.ProducerContext;
import com.carvetrace.sdk.persistence.ChainHead;
import com.carvetrace.sdk.persistence.ChainHeadStore;
import com.carvetrace.sdk.pii.EnvPseudonymKeyStore;
import com.carvetrace.sdk.pii.HmacPseudonymizer;
import com.carvetrace.sdk.pii.PII;
import com.carvetrace.sdk.pii.Pseudonymizer;
import com.carvetrace.sdk.pii.runtime.PiiAwareWrite;
import com.carvetrace.sdk.pro.producer.EventProducer;
import com.carvetrace.protocol.content.ContentRef;
import java.io.IOException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.spec.ECGenParameterSpec;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * End-to-end integration test exercising the full CarveTrace evidence stack :
 * <ol>
 *   <li>In-memory ProducerContext with chain primitives</li>
 *   <li>EventProducer fluent write builder</li>
 *   <li>@PII walker pseudonymizing a domain object before chain write</li>
 *   <li>Chain head extension across multiple events</li>
 * </ol>
 *
 * <p>Uses an in-memory ProducerContext stub instead of RocksDB to keep the test pure-Java
 * (the RocksDB test in the adapter module covers the real persistence path).
 */
class EndToEndChainTest {

    /** In-memory ProducerContext that holds events in a list. Single-writer enforced via synchronized. */
    static final class InMemoryProducerContext implements ProducerContext {
        private final String producerId;
        private final int shardId;
        private final KeyPair keyPair;
        private final List<CarveEvent> events = new ArrayList<>();
        private EventHash head = EventHash.GENESIS;
        private long seq = 0;
        private long hlc = 0;

        InMemoryProducerContext(String producerId, int shardId, KeyPair kp) {
            this.producerId = producerId;
            this.shardId = shardId;
            this.keyPair = kp;
        }

        @Override public String producerId() { return producerId; }
        @Override public int shardId() { return shardId; }
        @Override public EventHash currentHead() { return head; }
        @Override public byte[] producerKeyFingerprint() { return new byte[32]; }
        @Override public KeyPair keyPair() { return keyPair; }

        @Override
        public synchronized WriteResult writeEvent(byte[] payload, byte[] schemaHash, List<EventHash> intendedAfter) {
            hlc = Math.max(System.currentTimeMillis(), hlc + 1);
            byte[] hashBytes = new byte[32];
            // Synthetic hash : seq into bytes[0..7] + parent into [8..31]
            for (int i = 0; i < 8; i++) {
                hashBytes[i] = (byte) (seq >>> ((7 - i) * 8));
            }
            System.arraycopy(head.toByteArray(), 0, hashBytes, 8, 24);
            EventHash h = new EventHash(hashBytes);
            byte[] sh = schemaHash == null ? new byte[32] : schemaHash;
            CarveEvent event = new CarveEvent(
                    h, head, hlc, sh, new byte[32],
                    payload, new byte[64],
                    intendedAfter == null ? List.of() : intendedAfter);
            events.add(event);
            head = h;
            seq++;
            return new WriteResult.Written(event);
        }

        @Override
        public WriteResult writeEvent(byte[] payload, String eventType, byte[] schemaHash, List<EventHash> intendedAfter) {
            return writeEvent(payload, schemaHash, intendedAfter);
        }

        @Override
        public WriteResult writeRefEvent(ContentRef contentRef, byte[] schemaHash, List<EventHash> intendedAfter) {
            return writeEvent(contentRef.toString().getBytes(), schemaHash, intendedAfter);
        }

        @Override public Iterator<CarveEvent> events() { return events.iterator(); }
        @Override public void close() {}
    }

    static class PaymentEvent {
        String amount;
        @PII("customer_id") String customerId;
        @PII("email") String email;
        String currency;

        PaymentEvent(String a, String cid, String e, String c) {
            this.amount = a; this.customerId = cid; this.email = e; this.currency = c;
        }
        @Override public String toString() {
            return "amount=" + amount + ";customer=" + customerId + ";email=" + email + ";currency=" + currency;
        }
    }

    private KeyPair generateKey() throws Exception {
        KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
        g.initialize(new ECGenParameterSpec("secp256r1"));
        return g.generateKeyPair();
    }

    @Test
    void full_stack_payment_with_pii_pseudonymized() throws Exception {
        KeyPair kp = generateKey();
        InMemoryProducerContext ctx = new InMemoryProducerContext("payments", 0, kp);
        EventProducer producer = EventProducer.wrap(ctx);

        byte[] key = "test-key-32-bytes-exactly----abc".getBytes();
        Pseudonymizer p = new HmacPseudonymizer(new EnvPseudonymKeyStore("k", Map.of(
                "CARVETRACE_PII_KEY_K", Base64.getEncoder().encodeToString(key))));
        PiiAwareWrite piiWrite = new PiiAwareWrite(p);

        PaymentEvent payment = new PaymentEvent("100.00", "user-12345", "alice@example.com", "USD");

        // Write with PII pseudonymized
        CarveEvent result = producer.write()
                .piiPayload(payment, piiWrite)
                .eventType("payment.processed")
                .send();
        assertNotNull(result);
        assertEquals(1, ((List<CarveEvent>) ((Object) toList(ctx.events()))).size());
    }

    @Test
    void chain_extends_through_three_events() throws Exception {
        KeyPair kp = generateKey();
        InMemoryProducerContext ctx = new InMemoryProducerContext("p", 0, kp);
        EventProducer producer = EventProducer.wrap(ctx);

        EventHash h1 = producer.write().payload("a".getBytes()).send().hash();
        EventHash h2 = producer.write().payload("b".getBytes()).send().hash();
        EventHash h3 = producer.write().payload("c".getBytes()).send().hash();

        List<CarveEvent> all = toList(ctx.events());
        assertEquals(3, all.size());
        assertEquals(EventHash.GENESIS, all.get(0).parentHash());
        assertEquals(all.get(0).hash(), all.get(1).parentHash());
        assertEquals(all.get(1).hash(), all.get(2).parentHash());
        assertEquals(h3, ctx.currentHead());
    }

    @Test
    void intended_after_propagates_to_event() throws Exception {
        KeyPair kp = generateKey();
        InMemoryProducerContext ctx = new InMemoryProducerContext("p", 0, kp);
        EventProducer producer = EventProducer.wrap(ctx);

        EventHash first = producer.write().payload("first".getBytes()).send().hash();
        CarveEvent second = producer.write()
                .payload("second".getBytes())
                .intendedAfter(first)
                .send();
        assertEquals(List.of(first), second.intendedAfter());
    }

    private static <T> List<T> toList(Iterator<T> it) {
        List<T> out = new ArrayList<>();
        it.forEachRemaining(out::add);
        return out;
    }
}
