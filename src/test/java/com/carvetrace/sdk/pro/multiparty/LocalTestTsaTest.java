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

import com.carvetrace.sdk.pro.multiparty.testfixtures.LocalTestTsa;
import java.security.MessageDigest;
import java.time.Instant;
import org.bouncycastle.cms.CMSSignedData;
import org.bouncycastle.cms.SignerInformation;
import org.bouncycastle.cms.jcajce.JcaSimpleSignerInfoVerifierBuilder;
import org.bouncycastle.tsp.TimeStampToken;
import org.junit.jupiter.api.Test;

class LocalTestTsaTest {

    @Test
    void roundTripImprintProducesParsableToken() throws Exception {
        LocalTestTsa tsa = LocalTestTsa.generate();
        byte[] imprint = MessageDigest.getInstance("SHA-256")
                .digest("hello".getBytes());
        byte[] tokenDer = tsa.sign(imprint, Instant.parse("2026-05-12T14:32:18Z"));
        assertThat(tokenDer).isNotEmpty();

        TimeStampToken token = new TimeStampToken(new CMSSignedData(tokenDer));
        // messageImprint round-trips byte-for-byte
        assertThat(token.getTimeStampInfo().getMessageImprintDigest()).isEqualTo(imprint);
        // genTime truncated to seconds (RFC 3161 allows fractional seconds; we test value at
        // second resolution to keep the test resilient to TSA-side rounding).
        assertThat(token.getTimeStampInfo().getGenTime().toInstant().getEpochSecond())
                .isEqualTo(Instant.parse("2026-05-12T14:32:18Z").getEpochSecond());

        // CMS signature on the token verifies under the embedded TSA cert.
        SignerInformation signerInfo =
                token.toCMSSignedData().getSignerInfos().getSigners().iterator().next();
        boolean ok = signerInfo.verify(
                new JcaSimpleSignerInfoVerifierBuilder().build(tsa.tsaCert()));
        assertThat(ok).isTrue();
    }

    @Test
    void imprintLengthMustBe32() throws Exception {
        LocalTestTsa tsa = LocalTestTsa.generate();
        try {
            tsa.sign(new byte[] {1, 2, 3}, Instant.now());
            assertThat(false).as("expected IllegalArgumentException").isTrue();
        } catch (IllegalArgumentException expected) {
            // pass
        }
    }
}
