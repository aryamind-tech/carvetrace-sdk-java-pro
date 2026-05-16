/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.pro.producer;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import com.carvetrace.protocol.chain.HashComputer;
import com.carvetrace.protocol.content.ContentRef;
import com.carvetrace.protocol.event.CarveEvent;
import com.carvetrace.protocol.event.EventHash;
import com.carvetrace.protocol.producer.WriteResult;
import com.carvetrace.sdk.chain.ProducerContext;
import java.io.IOException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.spec.ECGenParameterSpec;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Regression test for v0.1 Issue 12.4 — {@code EventProducer.send()} used to pass the dedup
 * {@code idempotencyToken} into the {@code schemaHash} slot of the underlying
 * {@link ProducerContext#writeEvent(byte[], String, byte[], List, byte[])}, silently changing
 * every signed event's canonical preimage.
 *
 * <p>Two invariants this test pins :
 *
 * <ol>
 *   <li><strong>schemaHash IS in the canonical preimage</strong> — two writes with the same
 *       payload but different schemaHash MUST produce different event hashes.
 *   <li><strong>idempotencyToken is NOT in the canonical preimage</strong> — two writes with the
 *       same payload + schemaHash but different idempotencyToken MUST produce identical event
 *       hashes (since the token is a side-index concern, not a preimage field).
 * </ol>
 *
 * <p>The test uses a recording {@link ProducerContext} stub that captures the (payload, schemaHash,
 * intendedAfter) triple from each write so the assertions hit the bytes the producer actually
 * passed downstream — i.e. it would have failed under v0.1 because the recording stub would have
 * received {@code idempotencyToken} bytes in the {@code schemaHash} slot.
 */
class EventProducerSchemaHashFidelityTest {

    /** Records the (payload, schemaHash, intendedAfter) triples received by writeEvent. */
    static final class RecordingCtx implements ProducerContext {
        final List<byte[]> recordedSchemaHashes = new ArrayList<>();
        final List<byte[]> recordedPayloads = new ArrayList<>();
        final List<byte[]> recordedTokens = new ArrayList<>();
        EventHash head = EventHash.GENESIS;
        long hlc = 0;
        final KeyPair kp;

        RecordingCtx(KeyPair kp) { this.kp = kp; }

        @Override public String producerId() { return "test"; }
        @Override public int shardId() { return 0; }
        @Override public EventHash currentHead() { return head; }
        @Override public byte[] producerKeyFingerprint() { return new byte[32]; }
        @Override public KeyPair keyPair() { return kp; }

        @Override
        public synchronized WriteResult writeEvent(
                byte[] payload, byte[] schemaHash, List<EventHash> intendedAfter) {
            return writeEvent(payload, "", schemaHash, intendedAfter, null);
        }

        @Override
        public WriteResult writeEvent(
                byte[] payload, String eventType, byte[] schemaHash, List<EventHash> intendedAfter) {
            return writeEvent(payload, eventType, schemaHash, intendedAfter, null);
        }

        @Override
        public synchronized WriteResult writeEvent(
                byte[] payload, String eventType, byte[] schemaHash,
                List<EventHash> intendedAfter, byte[] idempotencyToken) {
            recordedPayloads.add(payload.clone());
            recordedSchemaHashes.add(schemaHash == null ? null : schemaHash.clone());
            recordedTokens.add(idempotencyToken == null ? null : idempotencyToken.clone());
            // Compute a real canonical preimage hash so chain advancement is deterministic.
            hlc++;
            byte[] sh = schemaHash == null ? new byte[32] : schemaHash;
            byte[] preimage =
                    HashComputer.preimage(
                            head, hlc, sh, new byte[32], payload,
                            intendedAfter == null ? List.of() : intendedAfter);
            EventHash h;
            try {
                h = new EventHash(MessageDigest.getInstance("SHA-256").digest(preimage));
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
            CarveEvent ev = new CarveEvent(
                    h, head, hlc, sh, new byte[32], payload, new byte[64],
                    intendedAfter == null ? List.of() : intendedAfter);
            head = h;
            return new WriteResult.Written(ev);
        }

        @Override
        public WriteResult writeRefEvent(
                ContentRef ref, byte[] schemaHash, List<EventHash> intendedAfter) {
            return writeEvent(ref.toString().getBytes(), schemaHash, intendedAfter);
        }

        @Override public Iterator<CarveEvent> events() { return List.<CarveEvent>of().iterator(); }
        @Override public void close() {}
    }

    private static KeyPair newKp() throws Exception {
        KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
        g.initialize(new ECGenParameterSpec("secp256r1"));
        return g.generateKeyPair();
    }

    @Test
    void schemaHash_explicitly_set_lands_in_preimage_slot() throws Exception {
        RecordingCtx ctx = new RecordingCtx(newKp());
        EventProducer producer = EventProducer.wrap(ctx);
        byte[] mySchema = new byte[32];
        for (int i = 0; i < 32; i++) mySchema[i] = (byte) (0xA0 + i);

        producer.write().payload("p".getBytes()).schemaHash(mySchema).send();

        assertEquals(1, ctx.recordedSchemaHashes.size());
        assertArrayEquals(mySchema, ctx.recordedSchemaHashes.get(0),
                "schemaHash from builder MUST be the schemaHash passed to writeEvent");
    }

    @Test
    void idempotency_token_does_NOT_leak_into_schema_hash_slot() throws Exception {
        // The v0.1 bug : .idempotencyToken(token) ended up as the schemaHash. v0.1.1 must keep
        // the schemaHash slot clean (zero bytes when not explicitly set) regardless of what
        // token the caller supplies.
        RecordingCtx ctx = new RecordingCtx(newKp());
        EventProducer producer = EventProducer.wrap(ctx);
        byte[] token = new byte[]{0x11, 0x22, 0x33, 0x44};

        producer.write().payload("p".getBytes()).idempotencyToken(token).send();

        assertArrayEquals(new byte[32], ctx.recordedSchemaHashes.get(0),
                "with no .schemaHash() call the slot MUST be zero-bytes, NOT the idem token");
        assertArrayEquals(token, ctx.recordedTokens.get(0),
                "the token MUST land in the dedicated idempotencyToken slot of the 5-arg call");
    }

    @Test
    void same_payload_different_schemaHash_yields_different_event_hashes() throws Exception {
        RecordingCtx ctxA = new RecordingCtx(newKp());
        RecordingCtx ctxB = new RecordingCtx(newKp());
        // Force the SAME signing key so producerKeyFingerprint is identical (RecordingCtx returns
        // a constant zero-fingerprint anyway, so this just makes the parallel explicit).
        EventProducer pa = EventProducer.wrap(ctxA);
        EventProducer pb = EventProducer.wrap(ctxB);

        byte[] schemaA = new byte[32]; schemaA[0] = (byte) 0x01;
        byte[] schemaB = new byte[32]; schemaB[0] = (byte) 0x02;

        EventHash hA = pa.write().payload("same".getBytes()).schemaHash(schemaA).send().hash();
        EventHash hB = pb.write().payload("same".getBytes()).schemaHash(schemaB).send().hash();

        assertNotEquals(hA, hB,
                "schemaHash IS in the canonical preimage — different schemaHash MUST yield"
                        + " different hashes for the same payload");
    }

    @Test
    void same_payload_different_idempotencyToken_yields_identical_event_hashes() throws Exception {
        RecordingCtx ctxA = new RecordingCtx(newKp());
        RecordingCtx ctxB = new RecordingCtx(newKp());
        EventProducer pa = EventProducer.wrap(ctxA);
        EventProducer pb = EventProducer.wrap(ctxB);

        byte[] tokenA = new byte[]{1, 2, 3, 4};
        byte[] tokenB = new byte[]{9, 8, 7, 6};

        EventHash hA = pa.write().payload("same".getBytes()).idempotencyToken(tokenA).send().hash();
        EventHash hB = pb.write().payload("same".getBytes()).idempotencyToken(tokenB).send().hash();

        assertEquals(hA, hB,
                "idempotencyToken is NOT in the canonical preimage — different tokens MUST"
                        + " produce identical event hashes for the same (payload, schemaHash,"
                        + " producerFingerprint, hlc, parent, intendedAfter) tuple");
    }
}
