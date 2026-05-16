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
import com.carvetrace.sdk.pro.multiparty.testfixtures.LocalTestCa;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * §6 producer-authority rule: signature order in the emitted envelope MUST equal the order of
 * the signer list passed to the producer. This is the byte-identity guarantee that downstream
 * Python and Rust verifiers depend on when they read {@code envelope.signatures[i].signer_role}.
 */
class EnvelopeProducerSignatureOrderTest {

    @Test
    void signatureOrderMatchesSignerListOrder() throws Exception {
        LocalTestCa ca = LocalTestCa.generate(
                "cn=Root,o=Test,c=US", "cn=Producer,o=Test,c=US");
        LocalTestCa.LeafIdentity auditor = ca.issueAdditionalLeaf("cn=Auditor,o=Test,c=US");
        LocalTestCa.LeafIdentity customer = ca.issueAdditionalLeaf("cn=Customer,o=Test,c=US");

        EnvelopeProducer.Request req = new EnvelopeProducer.Request();
        req.chainBytes = "order-test".getBytes();
        req.producerChain = List.of(ca.leafCert, ca.rootCert);
        // Deliberately non-alphabetical to confirm the producer doesn't reorder.
        req.signers.add(new EnvelopeProducer.SignerEntry(
                "producer", ca.leafKeyPair.getPrivate(), ca.leafSignerId, 1L));
        req.signers.add(new EnvelopeProducer.SignerEntry(
                "customer", customer.keyPair().getPrivate(), customer.signerId(), 2L));
        req.signers.add(new EnvelopeProducer.SignerEntry(
                "auditor", auditor.keyPair().getPrivate(), auditor.signerId(), 3L));

        EnvelopeProducer.Output out = EnvelopeProducer.produce(req);
        CtpEnvelope env = out.envelope();
        assertThat(env.getSignaturesList())
                .extracting(s -> s.getSignerRole())
                .containsExactly("producer", "customer", "auditor");
        assertThat(env.getSignaturesList())
                .extracting(s -> s.getSignedAtHlc())
                .containsExactly(1L, 2L, 3L);
    }
}
