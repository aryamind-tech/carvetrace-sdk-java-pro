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
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.cert.X509Certificate;
import java.security.spec.ECGenParameterSpec;
import java.time.Instant;
import java.util.Date;
import java.util.HexFormat;
import javax.security.auth.x500.X500Principal;
import org.bouncycastle.asn1.x509.BasicConstraints;
import org.bouncycastle.asn1.x509.Extension;
import org.bouncycastle.asn1.x509.ExtendedKeyUsage;
import org.bouncycastle.asn1.x509.KeyPurposeId;
import org.bouncycastle.asn1.x509.KeyUsage;
import org.bouncycastle.cert.X509v3CertificateBuilder;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.operator.ContentSigner;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;

/**
 * Test-only 2-level CA hierarchy (root → leaf) generated entirely in-process via BouncyCastle's
 * {@code JcaX509v3CertificateBuilder}. Used to populate the producer's {@code signer_chain} and
 * to feed the verifier's {@link com.carvetrace.verify.envelope.SignerTrustStore} so the X.509
 * chain check can validate without touching public CAs or the disk.
 *
 * <p>All certs are ECDSA P-256 / SHA-256. The root self-signs; the leaf is signed by the root.
 * Each cert is valid for ±1 day around the test's now() so notBefore/notAfter never trip a check.
 *
 * <p>Naming convention for the {@code signer_id} bytes: the lowercase-hex SHA-256 fingerprint of
 * the leaf's SubjectPublicKeyInfo DER (= the standard CarveTrace key fingerprint). The producer's
 * {@code Signature.signer_id} carries this byte string.
 */
public final class LocalTestCa {

    public final KeyPair rootKeyPair;
    public final X509Certificate rootCert;
    public final KeyPair leafKeyPair;
    public final X509Certificate leafCert;
    public final byte[] leafSignerId;

    private LocalTestCa(
            KeyPair root,
            X509Certificate rootCert,
            KeyPair leaf,
            X509Certificate leafCert,
            byte[] leafSignerId) {
        this.rootKeyPair = root;
        this.rootCert = rootCert;
        this.leafKeyPair = leaf;
        this.leafCert = leafCert;
        this.leafSignerId = leafSignerId;
    }

    /** Generate a fresh test CA hierarchy with the given root + leaf DNs. */
    public static LocalTestCa generate(String rootDn, String leafDn) throws Exception {
        KeyPair rootKp = generateEcP256();
        X509Certificate rootCert = selfSign(rootDn, rootKp);

        KeyPair leafKp = generateEcP256();
        X509Certificate leafCert =
                issueLeaf(leafDn, leafKp.getPublic(), rootDn, rootKp, /* timeStampingEku= */ false);

        byte[] signerId = sha256(leafKp.getPublic().getEncoded());
        return new LocalTestCa(rootKp, rootCert, leafKp, leafCert, signerId);
    }

    /** Convenience hex form of {@link #leafSignerId}. */
    public String leafSignerIdHex() {
        return HexFormat.of().formatHex(leafSignerId);
    }

    /** Generate a second leaf signed by the same root — useful for co-signer tests. */
    public LeafIdentity issueAdditionalLeaf(String leafDn) throws Exception {
        KeyPair kp = generateEcP256();
        X509Certificate cert = issueLeaf(leafDn, kp.getPublic(), rootCert.getSubjectX500Principal()
                .getName(), rootKeyPair, /* timeStampingEku= */ false);
        byte[] signerId = sha256(kp.getPublic().getEncoded());
        return new LeafIdentity(kp, cert, signerId);
    }

    /**
     * Generate a leaf cert with the {@code id-kp-timeStamping} EKU — required by RFC 3161 for a
     * TSA signing cert. BouncyCastle's {@link
     * org.bouncycastle.tsp.TimeStampTokenGenerator#generate} hard-rejects certs without this EKU.
     */
    public LeafIdentity issueTsaLeaf(String leafDn) throws Exception {
        KeyPair kp = generateEcP256();
        X509Certificate cert = issueLeaf(leafDn, kp.getPublic(), rootCert.getSubjectX500Principal()
                .getName(), rootKeyPair, /* timeStampingEku= */ true);
        byte[] signerId = sha256(kp.getPublic().getEncoded());
        return new LeafIdentity(kp, cert, signerId);
    }

    /** A leaf cert + key + signer-id triple. */
    public record LeafIdentity(KeyPair keyPair, X509Certificate cert, byte[] signerId) {
        public PublicKey publicKey() {
            return keyPair.getPublic();
        }
    }

    private static KeyPair generateEcP256() throws Exception {
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("EC");
        kpg.initialize(new ECGenParameterSpec("secp256r1"));
        return kpg.generateKeyPair();
    }

    private static X509Certificate selfSign(String dn, KeyPair kp) throws Exception {
        X500Principal subject = new X500Principal(dn);
        Instant now = Instant.now();
        X509v3CertificateBuilder builder =
                new JcaX509v3CertificateBuilder(
                        subject,
                        BigInteger.valueOf(System.currentTimeMillis()),
                        Date.from(now.minusSeconds(86400)),
                        Date.from(now.plusSeconds(86400 * 365)),
                        subject,
                        kp.getPublic());
        builder.addExtension(Extension.basicConstraints, true, new BasicConstraints(true));
        builder.addExtension(
                Extension.keyUsage,
                true,
                new KeyUsage(KeyUsage.keyCertSign | KeyUsage.cRLSign));
        ContentSigner signer =
                new JcaContentSignerBuilder("SHA256withECDSA").build(kp.getPrivate());
        return new JcaX509CertificateConverter().getCertificate(builder.build(signer));
    }

    private static X509Certificate issueLeaf(
            String subjectDn,
            java.security.PublicKey leafPub,
            String issuerDn,
            KeyPair issuerKp,
            boolean timeStampingEku)
            throws Exception {
        X500Principal subject = new X500Principal(subjectDn);
        X500Principal issuer = new X500Principal(issuerDn);
        Instant now = Instant.now();
        X509v3CertificateBuilder builder =
                new JcaX509v3CertificateBuilder(
                        issuer,
                        BigInteger.valueOf(System.nanoTime()),
                        Date.from(now.minusSeconds(86400)),
                        Date.from(now.plusSeconds(86400 * 30)),
                        subject,
                        leafPub);
        builder.addExtension(Extension.basicConstraints, false, new BasicConstraints(false));
        builder.addExtension(
                Extension.keyUsage,
                true,
                new KeyUsage(KeyUsage.digitalSignature | KeyUsage.nonRepudiation));
        if (timeStampingEku) {
            // RFC 3161: TSA cert MUST have EKU = id-kp-timeStamping. The EKU must be MARKED
            // CRITICAL per RFC 3161 §2.3 (and BouncyCastle enforces both presence and a single-
            // purpose EKU when validating tokens).
            builder.addExtension(
                    Extension.extendedKeyUsage,
                    true,
                    new ExtendedKeyUsage(KeyPurposeId.id_kp_timeStamping));
        }
        ContentSigner signer =
                new JcaContentSignerBuilder("SHA256withECDSA").build(issuerKp.getPrivate());
        return new JcaX509CertificateConverter().getCertificate(builder.build(signer));
    }

    private static byte[] sha256(byte[] in) throws Exception {
        return MessageDigest.getInstance("SHA-256").digest(in);
    }
}
