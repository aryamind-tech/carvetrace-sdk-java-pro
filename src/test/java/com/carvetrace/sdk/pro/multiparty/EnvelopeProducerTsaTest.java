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
import com.carvetrace.protocol.envelope.proto.TrustModel;
import com.carvetrace.sdk.pro.multiparty.testfixtures.LocalTestCa;
import com.carvetrace.sdk.pro.multiparty.testfixtures.LocalTestTsa;
import com.carvetrace.verify.envelope.EnvelopeVerifier;
import java.time.Instant;
import java.util.List;
import org.bouncycastle.cms.CMSSignedData;
import org.bouncycastle.tsp.TimeStampToken;
import org.junit.jupiter.api.Test;

class EnvelopeProducerTsaTest {

    @Test
    void tsaAnchoringEmbedsValidTokenWithMatchingImprint() throws Exception {
        LocalTestCa ca = LocalTestCa.generate(
                "cn=Root,o=Test,c=US", "cn=Producer,o=Test,c=US");
        LocalTestTsa tsa = LocalTestTsa.generate();
        Instant genTime = Instant.parse("2026-05-12T14:32:18Z");

        EnvelopeProducer.Request req = new EnvelopeProducer.Request();
        req.chainBytes = "chain-bytes-for-tsa-test".getBytes();
        req.producerChain = List.of(ca.leafCert, ca.rootCert);
        req.signers.add(new EnvelopeProducer.SignerEntry(
                "producer", ca.leafKeyPair.getPrivate(), ca.leafSignerId, 1L));
        req.trustModel = TrustModel.newBuilder().setTsaAuthorityRequired("rfc3161-only").build();
        req.tsa = imprint -> {
            try {
                return tsa.sign(imprint, genTime);
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        };

        EnvelopeProducer.Output out = EnvelopeProducer.produce(req);
        CtpEnvelope env = out.envelope();
        assertThat(env.getTsaToken()).isNotEqualTo(com.google.protobuf.ByteString.EMPTY);

        // Decode the embedded token and compare its messageImprint to the verifier's recompute.
        TimeStampToken token = new TimeStampToken(
                new CMSSignedData(env.getTsaToken().toByteArray()));
        byte[] expected = EnvelopeVerifier.recomputeTsaMessageImprint(env);
        assertThat(token.getTimeStampInfo().getMessageImprintDigest()).isEqualTo(expected);
    }
}
