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
package com.carvetrace.sdk.pro.multiparty.testfixtures;

import java.math.BigInteger;
import java.security.KeyPair;
import java.security.cert.X509Certificate;
import java.time.Instant;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.bouncycastle.asn1.ASN1ObjectIdentifier;
import org.bouncycastle.asn1.x509.AlgorithmIdentifier;
import org.bouncycastle.cert.X509CertificateHolder;
import org.bouncycastle.cert.jcajce.JcaCertStore;
import org.bouncycastle.cert.jcajce.JcaX509CertificateHolder;
import org.bouncycastle.cms.SignerInfoGenerator;
import org.bouncycastle.cms.jcajce.JcaSignerInfoGeneratorBuilder;
import org.bouncycastle.operator.ContentSigner;
import org.bouncycastle.operator.DigestCalculatorProvider;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;
import org.bouncycastle.operator.jcajce.JcaDigestCalculatorProviderBuilder;
import org.bouncycastle.tsp.TimeStampRequest;
import org.bouncycastle.tsp.TimeStampRequestGenerator;
import org.bouncycastle.tsp.TimeStampResponse;
import org.bouncycastle.tsp.TimeStampResponseGenerator;
import org.bouncycastle.tsp.TimeStampToken;
import org.bouncycastle.tsp.TimeStampTokenGenerator;

/**
 * Test-only RFC 3161 Time-Stamp Authority. Generates a synthetic TSA cert (issued by a
 * {@link LocalTestCa}-style hierarchy created inline), and signs supplied message imprints to
 * produce {@code TimeStampToken} DER bytes that BouncyCastle's verifier can parse + validate.
 *
 * <p>This is the only network-free path to generate RFC 3161 tokens for the Slice B fixtures.
 * Public TSAs (DigiCert, Sectigo, …) are not callable in a hermetic test environment; design doc
 * forbids network calls at runtime; tests run offline by policy.
 *
 * <p>The TSA cert is exposed via {@link #tsaCert()} so the test can add it to a {@link
 * com.carvetrace.verify.anchor.TsaTrustStore}.
 */
public final class LocalTestTsa {

    /** Policy OID used in the TSTInfo. Free-form for tests. */
    public static final ASN1ObjectIdentifier POLICY_OID =
            new ASN1ObjectIdentifier("1.3.6.1.4.1.99999.1");

    private final LocalTestCa hierarchy;
    private final X509Certificate tsaCert;
    private final KeyPair tsaKey;

    private LocalTestTsa(LocalTestCa hierarchy, X509Certificate tsaCert, KeyPair tsaKey) {
        this.hierarchy = hierarchy;
        this.tsaCert = tsaCert;
        this.tsaKey = tsaKey;
    }

    /**
     * Build a fresh TSA: spin up a CA hierarchy, issue a TSA leaf cert with the required
     * extendedKeyUsage = id-kp-timeStamping. Returns a TSA ready to sign imprints.
     */
    public static LocalTestTsa generate() throws Exception {
        LocalTestCa ca = LocalTestCa.generate(
                "cn=LocalTestTsa Root,o=CarveTrace Test,c=US",
                "cn=LocalTestTsa Intermediate,o=CarveTrace Test,c=US");
        // The "intermediate" leaf from generate() is unused — we issue a fresh TSA leaf with the
        // timeStamping EKU set (required by RFC 3161 §2.3).
        LocalTestCa.LeafIdentity tsaLeaf = ca.issueTsaLeaf(
                "cn=LocalTestTsa Signing Cert,o=CarveTrace Test,c=US");
        return new LocalTestTsa(ca, tsaLeaf.cert(), tsaLeaf.keyPair());
    }

    public X509Certificate tsaCert() {
        return tsaCert;
    }

    public X509Certificate rootCert() {
        return hierarchy.rootCert;
    }

    /**
     * Sign a messageImprint and return the DER bytes of the RFC 3161 {@link TimeStampToken}.
     *
     * @param messageImprint 32-byte SHA-256 digest
     * @param genTime         the TSA's claimed signing time
     */
    public byte[] sign(byte[] messageImprint, Instant genTime) throws Exception {
        if (messageImprint.length != 32) {
            throw new IllegalArgumentException(
                    "messageImprint must be 32 bytes (SHA-256), got " + messageImprint.length);
        }
        DigestCalculatorProvider digestProvider =
                new JcaDigestCalculatorProviderBuilder().build();
        ContentSigner contentSigner =
                new JcaContentSignerBuilder("SHA256withECDSA").build(tsaKey.getPrivate());
        X509CertificateHolder holder = new JcaX509CertificateHolder(tsaCert);
        // SHA-256 OID = 2.16.840.1.101.3.4.2.1
        AlgorithmIdentifier sha256 =
                new AlgorithmIdentifier(new ASN1ObjectIdentifier("2.16.840.1.101.3.4.2.1"));
        SignerInfoGenerator signerInfoGenerator =
                new JcaSignerInfoGeneratorBuilder(digestProvider).build(contentSigner, holder);
        TimeStampTokenGenerator tokenGen =
                new TimeStampTokenGenerator(
                        signerInfoGenerator, digestProvider.get(sha256), POLICY_OID);
        // Add the TSA cert + root cert to the embedded certs set so verifiers can pull them.
        tokenGen.addCertificates(new JcaCertStore(List.of(tsaCert, rootCert())));

        // Build the TSP request, asking for our policy OID explicitly so the response
        // generator's acceptedPolicies check passes, and certReq=true so the response embeds
        // the TSA cert chain in the SignedData (BC gates the cert embedding on certReq).
        TimeStampRequestGenerator reqGen = new TimeStampRequestGenerator();
        reqGen.setReqPolicy(POLICY_OID);
        reqGen.setCertReq(true);
        TimeStampRequest req = reqGen.generate(
                new ASN1ObjectIdentifier("2.16.840.1.101.3.4.2.1"), messageImprint);

        // Build the response — accept the single policy our token generator emits.
        Set<ASN1ObjectIdentifier> acceptedPolicies = new HashSet<>();
        acceptedPolicies.add(POLICY_OID);
        Set<ASN1ObjectIdentifier> acceptedAlgorithms = new HashSet<>();
        acceptedAlgorithms.add(new ASN1ObjectIdentifier("2.16.840.1.101.3.4.2.1"));
        TimeStampResponseGenerator respGen =
                new TimeStampResponseGenerator(
                        tokenGen, acceptedAlgorithms, acceptedPolicies, /* extensions= */ null);
        TimeStampResponse resp =
                respGen.generate(req, BigInteger.valueOf(System.currentTimeMillis()),
                        Date.from(genTime));
        // PKI status check is just for sanity.
        if (resp.getStatus() != 0 && resp.getStatus() != 1) {
            throw new IllegalStateException(
                    "TSA response status=" + resp.getStatus()
                            + " failInfo=" + resp.getFailInfo());
        }
        TimeStampToken token = resp.getTimeStampToken();
        return token.getEncoded();
    }
}
