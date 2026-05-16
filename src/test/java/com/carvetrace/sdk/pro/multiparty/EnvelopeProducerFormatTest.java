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
import com.carvetrace.verify.envelope.EnvelopeFileReader;
import java.util.List;
import org.junit.jupiter.api.Test;

class EnvelopeProducerFormatTest {

    @Test
    void emitsFormat2EnvelopeFrame() throws Exception {
        LocalTestCa ca = LocalTestCa.generate(
                "cn=Root,o=Test,c=US", "cn=Producer,o=Test,c=US");
        EnvelopeProducer.Request req = new EnvelopeProducer.Request();
        req.chainBytes = "fake-chain-bytes".getBytes();
        req.producerChain = List.of(ca.leafCert, ca.rootCert);
        req.signers.add(new EnvelopeProducer.SignerEntry(
                "producer", ca.leafKeyPair.getPrivate(), ca.leafSignerId, 1700000000_000L));

        EnvelopeProducer.Output out = EnvelopeProducer.produce(req);

        // The on-disk bytes start with CTP1 magic.
        assertThat(out.ctpBytes()[0]).isEqualTo((byte) 0x43); // 'C'
        assertThat(out.ctpBytes()[1]).isEqualTo((byte) 0x54); // 'T'
        assertThat(out.ctpBytes()[2]).isEqualTo((byte) 0x50); // 'P'
        assertThat(out.ctpBytes()[3]).isEqualTo((byte) 0x31); // '1'

        // The frame is parseable by the envelope reader and is recognised as v2.
        EnvelopeFileReader.Frame frame = EnvelopeFileReader.parse(out.ctpBytes());
        assertThat(frame.isEnvelopeV2()).isTrue();
        assertThat(frame.isWitnessV1()).isFalse();

        // The protobuf payload decodes back to a CtpEnvelope with format_version=2.
        CtpEnvelope env = CtpEnvelope.parseFrom(frame.payload());
        assertThat(env.getFormatVersion()).isEqualTo(2);
        assertThat(env.getMagic().toByteArray()).isEqualTo(new byte[] {0x43, 0x54, 0x50, 0x31});
    }
}
