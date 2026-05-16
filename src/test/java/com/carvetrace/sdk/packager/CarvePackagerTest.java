/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.packager;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import java.io.IOException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.spec.ECGenParameterSpec;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class CarvePackagerTest {

    private WitnessIdentity makeIdentity() throws Exception {
        KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
        g.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair kp = g.generateKeyPair();
        return new WitnessIdentity("test-witness", kp.getPrivate(), kp.getPublic());
    }

    private static final class CountingWriter implements CarvePackagerWriter {
        final AtomicInteger writes = new AtomicInteger();

        @Override
        public void write(String key, byte[] proofBytes) throws IOException {
            writes.incrementAndGet();
        }

        @Override
        public void close() throws IOException {}
    }

    @Test
    void constructor_null_args_rejected() throws Exception {
        WitnessIdentity id = makeIdentity();
        CountingWriter w = new CountingWriter();
        RotationPolicy r = new RotationPolicy(Duration.ofMinutes(1), 1000, 1_000_000);

        assertThrows(NullPointerException.class, () ->
                new CarvePackager(null, w, r, "log", null));
        assertThrows(NullPointerException.class, () ->
                new CarvePackager(id, null, r, "log", null));
        assertThrows(NullPointerException.class, () ->
                new CarvePackager(id, w, null, "log", null));
        assertThrows(NullPointerException.class, () ->
                new CarvePackager(id, w, r, null, null));
    }

    @Test
    void rotation_policy_record_accessors() {
        RotationPolicy r = new RotationPolicy(Duration.ofSeconds(30), 100, 1_000_000L);
        assertEquals(Duration.ofSeconds(30), r.interval());
        assertEquals(100L, r.maxEventCount());
        assertEquals(1_000_000L, r.maxSizeBytes());
    }

    @Test
    void witness_identity_record_accessors() throws Exception {
        WitnessIdentity id = makeIdentity();
        assertEquals("test-witness", id.instanceId());
        assertNotNull(id.signingKey());
        assertNotNull(id.verifyingKey());
    }

    @Test
    void empty_buffer_at_start() throws Exception {
        WitnessIdentity id = makeIdentity();
        CountingWriter w = new CountingWriter();
        RotationPolicy r = new RotationPolicy(Duration.ofMinutes(1), 1000, 1_000_000);
        try (CarvePackager p = new CarvePackager(id, w, r, "log", null)) {
            assertEquals(0, p.currentBufferSize());
        }
    }

    @Test
    void event_buffers_until_rotation() throws Exception {
        WitnessIdentity id = makeIdentity();
        CountingWriter w = new CountingWriter();
        // Large policy: nothing rotates
        RotationPolicy r = new RotationPolicy(Duration.ofHours(1), 1_000_000, 1_000_000_000L);
        try (CarvePackager p = new CarvePackager(id, w, r, "log", null)) {
            RawEvent e1 = new RawEvent("src", "off-1", 1L, new byte[0], new byte[]{1, 2, 3}, Map.of());
            RawEvent e2 = new RawEvent("src", "off-2", 2L, new byte[0], new byte[]{4, 5, 6}, Map.of());
            p.onEvent(e1);
            p.onEvent(e2);
            assertEquals(2, p.currentBufferSize());
            assertEquals(0, w.writes.get(), "no rotation, no writes");
        }
    }

    @Test
    void force_rotate_triggers_write() throws Exception {
        WitnessIdentity id = makeIdentity();
        CountingWriter w = new CountingWriter();
        RotationPolicy r = new RotationPolicy(Duration.ofHours(1), 1_000_000, 1_000_000_000L);
        try (CarvePackager p = new CarvePackager(id, w, r, "log", null)) {
            p.onEvent(new RawEvent("src", "off-1", 1L, new byte[0], new byte[]{1}, Map.of()));
            p.forceRotate();
            assertEquals(1, w.writes.get(), "forceRotate emits a .ctp");
            assertEquals(0, p.currentBufferSize(), "buffer cleared after rotation");
        }
    }
}
