/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 *
 * This file is part of Carvetrace commercial software.
 * Use is governed by the proprietary license at the repository root
 * (see LICENSE file). Commercial license terms apply.
 *
 * Unauthorized copying, distribution, modification, or use of this
 * file, via any medium, is strictly prohibited.
 */
package com.carvetrace.sdk.pro.runtime;

import static org.assertj.core.api.Assertions.assertThat;

import com.carvetrace.protocol.crypto.KeyFingerprint;
import com.carvetrace.protocol.event.EventHash;
import com.carvetrace.protocol.event.CarveEvent;
import com.carvetrace.protocol.time.HybridLogicalClock;
import com.carvetrace.sdk.EventSigner;
import com.carvetrace.sdk.annotations.CarveConsumer;
import com.carvetrace.sdk.annotations.CarveProducer;
import com.carvetrace.sdk.annotations.Ordering;
import com.carvetrace.sdk.pro.consumer.ConsumerDispatcher;
import com.carvetrace.sdk.pro.persistence.internal.EmbeddedChainHeadStore;
import com.carvetrace.sdk.pro.persistence.internal.EmbeddedConsumerCheckpointer;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.spec.ECGenParameterSpec;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CarveAnnotationRegistrarTest {

    static final class PaymentProducer {
        @CarveProducer
        public void emit() {}
    }

    static final class OrderConsumer {
        final List<CarveEvent> received = Collections.synchronizedList(new ArrayList<>());

        @CarveConsumer(from = "orders", ordering = Ordering.CHAIN)
        public void onOrder(CarveEvent event) {
            received.add(event);
        }
    }

    static final class FailingConsumer {
        @CarveConsumer(from = "x", ordering = Ordering.CHAIN)
        public void boom(CarveEvent event) {
            throw new IllegalStateException("explode");
        }
    }

    @Test
    void registerProducerCountsButRequiresExplicitInvocation(@TempDir Path tmp) throws Exception {
        CarveRuntime rt = freshRuntime(tmp);
        CarveAnnotationRegistrar reg = new CarveAnnotationRegistrar(rt);
        assertThat(reg.register(new PaymentProducer())).isEqualTo(1);
        // Producer methods are informational only in v0.1.0 (documented contract).
        assertThat(reg.registeredConsumerIds()).isEmpty();
    }

    @Test
    void registerConsumerWiresDispatcher(@TempDir Path tmp) throws Exception {
        CarveRuntime rt = freshRuntime(tmp);
        CarveAnnotationRegistrar reg = new CarveAnnotationRegistrar(rt);
        OrderConsumer bean = new OrderConsumer();
        assertThat(reg.register(bean)).isEqualTo(1);

        ConsumerDispatcher d = reg.dispatcherFor("OrderConsumer.onOrder");
        assertThat(d).isNotNull();

        CarveEvent e = sampleEvent(0xAA);
        d.onEvent(e);
        assertThat(bean.received).containsExactly(e);

        CarveMetrics.ConsumerStats stats = rt.metrics().snapshotConsumer("OrderConsumer.onOrder");
        assertThat(stats.invocations()).isEqualTo(1L);
        assertThat(stats.errors()).isZero();
    }

    @Test
    void consumerExceptionRecordedInMetrics(@TempDir Path tmp) throws Exception {
        CarveRuntime rt = freshRuntime(tmp);
        CarveAnnotationRegistrar reg = new CarveAnnotationRegistrar(rt);
        reg.register(new FailingConsumer());

        ConsumerDispatcher d = reg.dispatcherFor("FailingConsumer.boom");
        org.junit.jupiter.api.Assertions.assertThrows(
                IllegalStateException.class, () -> d.onEvent(sampleEvent(0xCC)));

        CarveMetrics.ConsumerStats stats = rt.metrics().snapshotConsumer("FailingConsumer.boom");
        assertThat(stats.errors()).isEqualTo(1L);
    }

    @Test
    void consumerCheckpointAdvancesAfterDelivery(@TempDir Path tmp) throws Exception {
        CarveRuntime rt = freshRuntime(tmp);
        CarveAnnotationRegistrar reg = new CarveAnnotationRegistrar(rt);
        reg.register(new OrderConsumer());

        ConsumerDispatcher d = reg.dispatcherFor("OrderConsumer.onOrder");
        CarveEvent e = sampleEvent(0xAA);
        d.onEvent(e);

        // Checkpoint is keyed by consumerId-as-producerId (v0.1.0 simplification).
        var head = rt.consumerCheckpointer().getCheckpoint(
                "OrderConsumer.onOrder", "OrderConsumer.onOrder").orElseThrow();
        assertThat(head.hash()).isEqualTo(e.hash());
    }

    private static CarveRuntime freshRuntime(Path tmp) throws Exception {
        EmbeddedChainHeadStore head = new EmbeddedChainHeadStore(tmp.resolve("h"));
        EmbeddedConsumerCheckpointer cp = new EmbeddedConsumerCheckpointer(tmp.resolve("cp"));
        KeyPair kp = freshEcdsaKeyPair();
        return CarveRuntime.builder()
                .chainHeadStore(head)
                .consumerCheckpointer(cp)
                .signer(new EventSigner(kp.getPrivate()))
                .producerKeyFingerprint(KeyFingerprint.fingerprint(kp.getPublic()))
                .clock(new HybridLogicalClock())
                .sink(e -> {})
                .build();
    }

    private static KeyPair freshEcdsaKeyPair() throws Exception {
        KeyPairGenerator gen = KeyPairGenerator.getInstance("EC");
        gen.initialize(new ECGenParameterSpec("secp256r1"));
        return gen.generateKeyPair();
    }

    private static CarveEvent sampleEvent(int hashByte) {
        byte[] hash = new byte[32];
        java.util.Arrays.fill(hash, (byte) hashByte);
        return new CarveEvent(
                new EventHash(hash),
                EventHash.GENESIS,
                1L,
                new byte[32],
                new byte[32],
                "p".getBytes(),
                new byte[64],
                List.of());
    }
}
