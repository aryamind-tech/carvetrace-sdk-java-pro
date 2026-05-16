/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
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

class CrossProducerCausalTest {

    static final class Ctx implements ProducerContext {
        final String pid;
        final List<CarveEvent> events = new ArrayList<>();
        EventHash head = EventHash.GENESIS;
        long seq = 0, hlc = 0;
        final KeyPair kp;
        Ctx(String pid, KeyPair kp) { this.pid = pid; this.kp = kp; }
        @Override public String producerId() { return pid; }
        @Override public int shardId() { return 0; }
        @Override public EventHash currentHead() { return head; }
        @Override public byte[] producerKeyFingerprint() { return new byte[32]; }
        @Override public KeyPair keyPair() { return kp; }
        @Override public synchronized WriteResult writeEvent(byte[] payload, byte[] schemaHash, List<EventHash> intendedAfter) {
            byte[] sh = schemaHash == null ? new byte[32] : schemaHash;
            hlc++; seq++;
            byte[] hashBytes = new byte[32];
            // Use pid in hash so two producers don't collide
            hashBytes[0] = (byte) pid.hashCode();
            for (int i = 1; i < 8; i++) hashBytes[i] = (byte) (seq >>> ((7 - i) * 8));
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
    void cross_producer_intended_after_links_chains() throws Exception {
        // Two independent producer chains (e.g., payments + audits)
        Ctx paymentsCtx = new Ctx("payments", generateKey());
        Ctx auditsCtx = new Ctx("audits", generateKey());
        EventProducer payments = EventProducer.wrap(paymentsCtx);
        EventProducer audits = EventProducer.wrap(auditsCtx);

        // Payment producer writes a payment event
        CarveEvent payment = payments.write()
                .payload("payment-100USD".getBytes())
                .eventType("payment.processed")
                .send();

        // Audit producer writes a corresponding audit event linked to the payment via intended_after
        CarveEvent audit = audits.write()
                .payload("audit-confirms-100USD".getBytes())
                .eventType("payment.audit")
                .intendedAfter(payment.hash())
                .send();

        // Verify cross-producer link
        assertEquals(List.of(payment.hash()), audit.intendedAfter(),
                "audit event cryptographically references payment via intended_after");
        // Two distinct chains
        assertEquals(1, paymentsCtx.events.size());
        assertEquals(1, auditsCtx.events.size());
        // Different producer hashes (no chain collision)
        assertNotEquals(payment.hash(), audit.hash());
        // Each chain has its own GENESIS parent
        assertEquals(EventHash.GENESIS, payment.parentHash());
        assertEquals(EventHash.GENESIS, audit.parentHash());
    }

    @Test
    void multiple_intended_after_aggregation_pattern() throws Exception {
        // Aggregation producer pattern: consume from N input chains, emit ONE event
        // that intended_after the latest hash from each input
        Ctx orderCtx = new Ctx("orders", generateKey());
        Ctx inventoryCtx = new Ctx("inventory", generateKey());
        Ctx shippingCtx = new Ctx("shipping", generateKey());
        EventProducer orders = EventProducer.wrap(orderCtx);
        EventProducer inventory = EventProducer.wrap(inventoryCtx);
        EventProducer shipping = EventProducer.wrap(shippingCtx);

        CarveEvent order = orders.write().payload("order-123".getBytes()).send();
        CarveEvent stock = inventory.write().payload("inv-confirmed".getBytes()).send();
        CarveEvent ship = shipping.write().payload("shipped".getBytes()).send();

        // Aggregation producer (e.g., billing) emits ONE event that references all three
        Ctx billingCtx = new Ctx("billing", generateKey());
        EventProducer billing = EventProducer.wrap(billingCtx);
        CarveEvent invoice = billing.write()
                .payload("invoice-finalized".getBytes())
                .intendedAfter(order.hash(), stock.hash(), ship.hash())
                .send();

        assertEquals(3, invoice.intendedAfter().size());
        assertTrue(invoice.intendedAfter().contains(order.hash()));
        assertTrue(invoice.intendedAfter().contains(stock.hash()));
        assertTrue(invoice.intendedAfter().contains(ship.hash()));
    }
}
