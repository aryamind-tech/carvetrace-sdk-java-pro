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
import com.carvetrace.verify.crypto.SignatureVerifier;
import java.util.List;
import org.junit.jupiter.api.Test;

class EnvelopeProducerMultiSignerTest {

    @Test
    void producerPlusAuditorCoSign() throws Exception {
        LocalTestCa ca = LocalTestCa.generate(
                "cn=Root,o=Test,c=US", "cn=Producer,o=Test,c=US");
        LocalTestCa.LeafIdentity auditor = ca.issueAdditionalLeaf("cn=Auditor,o=Test,c=US");

        EnvelopeProducer.Request req = new EnvelopeProducer.Request();
        req.chainBytes = "shared-chain-bytes".getBytes();
        req.producerChain = List.of(ca.leafCert, ca.rootCert);
        req.signers.add(new EnvelopeProducer.SignerEntry(
                "producer", ca.leafKeyPair.getPrivate(), ca.leafSignerId, 1700000000_000L));
        req.signers.add(new EnvelopeProducer.SignerEntry(
                "auditor", auditor.keyPair().getPrivate(), auditor.signerId(),
                1700000001_000L));

        EnvelopeProducer.Output out = EnvelopeProducer.produce(req);
        CtpEnvelope env = out.envelope();
        assertThat(env.getSignaturesCount()).isEqualTo(2);
        // §6 producer-authority order rule.
        assertThat(env.getSignatures(0).getSignerRole()).isEqualTo("producer");
        assertThat(env.getSignatures(1).getSignerRole()).isEqualTo("auditor");

        // Each signature verifies against its signer's public key.
        SignatureVerifier prod = new SignatureVerifier(ca.leafKeyPair.getPublic());
        SignatureVerifier aud = new SignatureVerifier(auditor.publicKey());
        assertThat(prod.verify(req.chainBytes,
                env.getSignatures(0).getSignatureValue().toByteArray())).isTrue();
        assertThat(aud.verify(req.chainBytes,
                env.getSignatures(1).getSignatureValue().toByteArray())).isTrue();
    }
}
