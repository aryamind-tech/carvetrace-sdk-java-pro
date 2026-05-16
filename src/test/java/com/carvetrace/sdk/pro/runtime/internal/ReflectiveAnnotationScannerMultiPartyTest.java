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

import com.carvetrace.sdk.annotations.CarveProducer;
import com.carvetrace.sdk.pro.runtime.AnnotatedMethod;
import java.util.List;
import org.junit.jupiter.api.Test;

class ReflectiveAnnotationScannerMultiPartyTest {

    static final class CoSignerHolder {
        @CarveProducer(coSigners = {"reviewer-key", "supervisor-key"})
        public void approve() {}
    }

    static final class ThresholdHolder {
        @CarveProducer(
                thresholdSigners = {"member-1", "member-2", "member-3", "member-4"},
                thresholdRequired = 3)
        public void boardDecision() {}
    }

    static final class BothHolder {
        @CarveProducer(coSigners = {"a"}, thresholdSigners = {"b"})
        public void invalid() {}
    }

    static final class BadThresholdHolder {
        @CarveProducer(thresholdSigners = {"a"}, thresholdRequired = 99)
        public void invalid() {}
    }

    static final class PlainHolder {
        @CarveProducer
        public void single() {}
    }

    @Test
    void coSignersScanned() {
        List<AnnotatedMethod> ms = ReflectiveAnnotationScanner.scan(CoSignerHolder.class);
        assertThat(ms).hasSize(1);
        AnnotatedMethod m = ms.get(0);
        assertThat(m.isMultiParty()).isTrue();
        assertThat(m.coSignerAliases()).containsExactly("reviewer-key", "supervisor-key");
        assertThat(m.thresholdRequired()).isEqualTo(0);
    }

    @Test
    void thresholdSignersScanned() {
        List<AnnotatedMethod> ms = ReflectiveAnnotationScanner.scan(ThresholdHolder.class);
        assertThat(ms).hasSize(1);
        AnnotatedMethod m = ms.get(0);
        assertThat(m.isMultiParty()).isTrue();
        assertThat(m.coSignerAliases())
                .containsExactly("member-1", "member-2", "member-3", "member-4");
        assertThat(m.thresholdRequired()).isEqualTo(3);
    }

    @Test
    void bothCoSignersAndThresholdRejected() {
        assertThatThrownBy(() -> ReflectiveAnnotationScanner.scan(BothHolder.class))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("mutually exclusive");
    }

    @Test
    void badThresholdRejected() {
        assertThatThrownBy(() -> ReflectiveAnnotationScanner.scan(BadThresholdHolder.class))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("thresholdRequired");
    }

    @Test
    void plainProducerIsNotMultiParty() {
        List<AnnotatedMethod> ms = ReflectiveAnnotationScanner.scan(PlainHolder.class);
        assertThat(ms).hasSize(1);
        AnnotatedMethod m = ms.get(0);
        assertThat(m.isMultiParty()).isFalse();
        assertThat(m.coSignerAliases()).isEmpty();
        assertThat(m.thresholdRequired()).isEqualTo(0);
    }
}
