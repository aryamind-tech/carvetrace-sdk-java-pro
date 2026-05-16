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
package com.carvetrace.sdk.pro.multiparty;

import static org.assertj.core.api.Assertions.assertThat;

import com.carvetrace.protocol.envelope.proto.CtpEnvelope;
import com.carvetrace.protocol.envelope.proto.ThresholdPolicy;
import com.carvetrace.sdk.pro.multiparty.testfixtures.LocalTestCa;
import java.util.List;
import org.junit.jupiter.api.Test;

class EnvelopeProducerThresholdTest {

    @Test
    void thresholdPolicyEmittedIntoEnvelope() throws Exception {
        LocalTestCa ca = LocalTestCa.generate(
                "cn=Root,o=Test,c=US", "cn=Producer,o=Test,c=US");
        LocalTestCa.LeafIdentity auditor = ca.issueAdditionalLeaf("cn=Auditor,o=Test,c=US");
        EnvelopeProducer.Request req = new EnvelopeProducer.Request();
        req.chainBytes = "chain".getBytes();
        req.producerChain = List.of(ca.leafCert, ca.rootCert);
        req.signers.add(new EnvelopeProducer.SignerEntry(
                "producer", ca.leafKeyPair.getPrivate(), ca.leafSignerId, 1L));
        req.signers.add(new EnvelopeProducer.SignerEntry(
                "auditor", auditor.keyPair().getPrivate(), auditor.signerId(), 2L));
        req.thresholdPolicy = ThresholdPolicy.newBuilder()
                .setMinSigners(2)
                .addRequiredRoles("producer")
                .addRequiredRoles("auditor")
                .build();

        EnvelopeProducer.Output out = EnvelopeProducer.produce(req);
        CtpEnvelope env = out.envelope();
        assertThat(env.hasThresholdPolicy()).isTrue();
        assertThat(env.getThresholdPolicy().getMinSigners()).isEqualTo(2);
        assertThat(env.getThresholdPolicy().getRequiredRolesList())
                .containsExactly("producer", "auditor");
    }
}
