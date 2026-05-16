/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.packager;

import static org.junit.jupiter.api.Assertions.assertEquals;
import java.io.IOException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.spec.ECGenParameterSpec;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class CarvePackagerRotationTest {

    private static final class CountingWriter implements CarvePackagerWriter {
        final AtomicInteger writes = new AtomicInteger();
        @Override public void write(String key, byte[] proofBytes) throws IOException {
            writes.incrementAndGet();
        }
        @Override public void close() throws IOException {}
    }

    private WitnessIdentity makeIdentity() throws Exception {
        KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
        g.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair kp = g.generateKeyPair();
        return new WitnessIdentity("test-witness", kp.getPrivate(), kp.getPublic());
    }

    @Test
    void on_rotation_timer_with_buffer_rotates() throws Exception {
        WitnessIdentity id = makeIdentity();
        CountingWriter w = new CountingWriter();
        // Time-based rotation small, but explicit timer fire
        RotationPolicy r = new RotationPolicy(Duration.ofMillis(1), 1_000_000, 1_000_000_000L);
        try (CarvePackager p = new CarvePackager(id, w, r, "log", null)) {
            p.onEvent(new RawEvent("src", "off-1", 1L, new byte[0], new byte[]{1}, Map.of()));
            assertEquals(1, p.currentBufferSize());
            // Wait long enough that elapsed > interval (1ms)
            Thread.sleep(10);
            p.onRotationTimer();
            assertEquals(1, w.writes.get(), "rotation timer with buffered event triggers write");
            assertEquals(0, p.currentBufferSize(), "buffer cleared");
        }
    }

    @Test
    void on_rotation_timer_with_empty_buffer_noop() throws Exception {
        WitnessIdentity id = makeIdentity();
        CountingWriter w = new CountingWriter();
        RotationPolicy r = new RotationPolicy(Duration.ofMillis(1), 1_000_000, 1_000_000_000L);
        try (CarvePackager p = new CarvePackager(id, w, r, "log", null)) {
            p.onRotationTimer();  // no events buffered
            assertEquals(0, w.writes.get(), "empty buffer rotation is a no-op");
        }
    }

    @Test
    void size_triggered_rotation() throws Exception {
        WitnessIdentity id = makeIdentity();
        CountingWriter w = new CountingWriter();
        // Tiny size threshold → rotation fires after a single large event
        RotationPolicy r = new RotationPolicy(Duration.ofHours(1), 1_000_000, 10);
        try (CarvePackager p = new CarvePackager(id, w, r, "log", null)) {
            p.onEvent(new RawEvent("src", "off-1", 1L, new byte[0], new byte[20], Map.of()));
            assertEquals(1, w.writes.get(), "size-triggered rotation fires automatically");
        }
    }

    @Test
    void count_triggered_rotation() throws Exception {
        WitnessIdentity id = makeIdentity();
        CountingWriter w = new CountingWriter();
        // Rotation after 2 events
        RotationPolicy r = new RotationPolicy(Duration.ofHours(1), 2, 1_000_000_000L);
        try (CarvePackager p = new CarvePackager(id, w, r, "log", null)) {
            p.onEvent(new RawEvent("src", "off-1", 1L, new byte[0], new byte[]{1}, Map.of()));
            assertEquals(0, w.writes.get(), "after 1 event, no rotation");
            p.onEvent(new RawEvent("src", "off-2", 2L, new byte[0], new byte[]{2}, Map.of()));
            assertEquals(1, w.writes.get(), "count-triggered rotation fires after 2");
        }
    }
}
