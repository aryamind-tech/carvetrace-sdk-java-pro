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
package com.carvetrace.sdk.pro.runtime.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.carvetrace.sdk.annotations.CarveAggregationProducer;
import com.carvetrace.sdk.annotations.CarveConsumer;
import com.carvetrace.sdk.annotations.CarveProducer;
import com.carvetrace.sdk.annotations.Ordering;
import com.carvetrace.sdk.pro.runtime.AnnotatedMethod;
import java.util.List;
import org.junit.jupiter.api.Test;

class ReflectiveAnnotationScannerTest {

    static final class PaymentProducer {
        @CarveProducer
        public void emit() {}

        public void notAnnotated() {}
    }

    static final class OrderConsumer {
        @CarveConsumer(from = "orders", ordering = Ordering.CAUSAL)
        public void onOrder() {}
    }

    static final class JoinAggregator {
        @CarveAggregationProducer(
                inputs = {"a", "b"},
                output = "ab",
                correlationKey = "id")
        public void onPair() {}
    }

    static final class ConflictingMethod {
        @CarveProducer
        @CarveConsumer
        public void mixed() {}
    }

    @Test
    void scanFindsProducer() {
        List<AnnotatedMethod> found = ReflectiveAnnotationScanner.scan(PaymentProducer.class);
        assertThat(found).hasSize(1);
        AnnotatedMethod m = found.get(0);
        assertThat(m.kind()).isEqualTo(AnnotatedMethod.Kind.PRODUCER);
        assertThat(m.producerId()).isEqualTo("paymentproducer");
        assertThat(m.method().getName()).isEqualTo("emit");
    }

    @Test
    void scanFindsConsumer() {
        List<AnnotatedMethod> found = ReflectiveAnnotationScanner.scan(OrderConsumer.class);
        assertThat(found).hasSize(1);
        AnnotatedMethod m = found.get(0);
        assertThat(m.kind()).isEqualTo(AnnotatedMethod.Kind.CONSUMER);
        assertThat(m.consumerId()).isEqualTo("OrderConsumer.onOrder");
        assertThat(m.ordering()).isEqualTo(Ordering.CAUSAL);
    }

    @Test
    void scanFindsAggregationProducer() {
        List<AnnotatedMethod> found = ReflectiveAnnotationScanner.scan(JoinAggregator.class);
        assertThat(found).hasSize(1);
        AnnotatedMethod m = found.get(0);
        assertThat(m.kind()).isEqualTo(AnnotatedMethod.Kind.AGGREGATION_PRODUCER);
        assertThat(m.producerId()).isEqualTo("joinaggregator");
    }

    @Test
    void scanIgnoresUnannotatedMethods() {
        List<AnnotatedMethod> found = ReflectiveAnnotationScanner.scan(PaymentProducer.class);
        assertThat(found.stream().map(am -> am.method().getName()))
                .doesNotContain("notAnnotated");
    }

    @Test
    void multipleAnnotationsOnOneMethodRejected() {
        assertThatThrownBy(() -> ReflectiveAnnotationScanner.scan(ConflictingMethod.class))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("mutually exclusive");
    }

    @Test
    void scanAllAggregatesAcrossClasses() {
        List<AnnotatedMethod> found =
                ReflectiveAnnotationScanner.scanAll(
                        List.of(PaymentProducer.class, OrderConsumer.class, JoinAggregator.class));
        assertThat(found).hasSize(3);
        assertThat(found.stream().map(AnnotatedMethod::kind))
                .containsExactlyInAnyOrder(
                        AnnotatedMethod.Kind.PRODUCER,
                        AnnotatedMethod.Kind.CONSUMER,
                        AnnotatedMethod.Kind.AGGREGATION_PRODUCER);
    }

    @Test
    void emptyClassReturnsEmptyList() {
        List<AnnotatedMethod> found = ReflectiveAnnotationScanner.scan(Object.class);
        assertThat(found).isEmpty();
    }
}
