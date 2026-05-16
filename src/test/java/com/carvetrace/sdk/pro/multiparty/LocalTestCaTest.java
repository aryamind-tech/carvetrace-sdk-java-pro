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

import com.carvetrace.sdk.pro.multiparty.testfixtures.LocalTestCa;
import java.security.cert.CertPath;
import java.security.cert.CertPathValidator;
import java.security.cert.CertificateFactory;
import java.security.cert.PKIXParameters;
import java.security.cert.TrustAnchor;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class LocalTestCaTest {

    @Test
    void generateBuildsRootAndLeaf() throws Exception {
        LocalTestCa ca = LocalTestCa.generate(
                "cn=Root,o=Test,c=US", "cn=Leaf,o=Test,c=US");
        assertThat(ca.rootCert).isNotNull();
        assertThat(ca.leafCert).isNotNull();
        assertThat(ca.leafSignerId).hasSize(32);
    }

    @Test
    void chainValidatesAgainstCertPathValidator() throws Exception {
        LocalTestCa ca = LocalTestCa.generate(
                "cn=Root,o=Test,c=US", "cn=Leaf,o=Test,c=US");
        // Build a leaf-only path; root is the trust anchor.
        CertificateFactory cf = CertificateFactory.getInstance("X.509");
        CertPath path = cf.generateCertPath(List.of(ca.leafCert));
        Set<TrustAnchor> anchors = Set.of(new TrustAnchor(ca.rootCert, null));
        PKIXParameters params = new PKIXParameters(anchors);
        params.setRevocationEnabled(false);
        CertPathValidator validator = CertPathValidator.getInstance("PKIX");
        // Must not throw.
        validator.validate(path, params);
    }

    @Test
    void issueAdditionalLeafChainsToSameRoot() throws Exception {
        LocalTestCa ca = LocalTestCa.generate(
                "cn=Root,o=Test,c=US", "cn=Leaf 1,o=Test,c=US");
        LocalTestCa.LeafIdentity extra = ca.issueAdditionalLeaf("cn=Leaf 2,o=Test,c=US");
        // Validate the extra leaf to the same root.
        CertificateFactory cf = CertificateFactory.getInstance("X.509");
        CertPath path = cf.generateCertPath(List.of(extra.cert()));
        Set<TrustAnchor> anchors = Set.of(new TrustAnchor(ca.rootCert, null));
        PKIXParameters params = new PKIXParameters(anchors);
        params.setRevocationEnabled(false);
        CertPathValidator.getInstance("PKIX").validate(path, params);
    }
}
