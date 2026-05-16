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

import com.carvetrace.protocol.envelope.proto.CertificateChain;
import com.carvetrace.protocol.envelope.proto.CtpEnvelope;
import com.carvetrace.protocol.envelope.proto.Signature;
import com.carvetrace.protocol.envelope.proto.ThresholdPolicy;
import com.carvetrace.protocol.envelope.proto.TrustModel;
import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.dataformat.cbor.CBORFactory;
import com.fasterxml.jackson.dataformat.cbor.CBORGenerator;
import com.google.protobuf.ByteString;
import com.google.protobuf.CodedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.PrivateKey;
import java.security.Security;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import org.bouncycastle.jce.provider.BouncyCastleProvider;

/**
 * Slice-B canonical Java producer for CTP {@code format_version = 2} envelopes. Sibling of the
 * existing single-event {@link MultiPartyProducerInvoker}; differs in that this producer emits a
 * complete {@code .ctp} envelope (CTP1 magic + CBOR header + protobuf {@code CtpEnvelope}) given
 * pre-built {@code chain} bytes (a serialised {@code CtpWitnessProof}) plus a list of signers,
 * not single chain events.
 *
 * <p>Why a sibling rather than an in-place extension: {@link MultiPartyProducerInvoker} delivers
 * to an {@link com.carvetrace.sdk.pro.runtime.EventSink} one chain event at a time; envelope
 * production happens once per audit period (= many events). Conflating the two would entangle
 * runtime event sinking with file-level envelope authoring. Both classes use the same
 * BouncyCastle/JCA toolbox; the envelope producer relies on the in-process JCA EC provider
 * for ECDSA P-256 signing.
 *
 * <p>Format of emitted bytes (CTP_EVIDENCE_DESIGN §1):
 *
 * <pre>
 *   [4 bytes "CTP1"] [CBOR header v=1, alg=SHA256, ct="application/carvetrace.envelope.v2",
 *                     enc="identity", h=sha256(payload), len=payload.length]
 *   [serialised CtpEnvelope]
 * </pre>
 *
 * <p>Per §2.2 the TSA messageImprint is computed over the envelope serialised WITHOUT
 * {@code tsa_token} and {@code trust_model}, using deterministic protobuf serialisation. This
 * lets a producer:
 *
 * <ol>
 *   <li>Sign {@code chain} to populate {@code signatures}
 *   <li>Compute the imprint, call the TSA, embed the returned token in {@code tsa_token}
 *   <li>Set {@code trust_model} and finalise the envelope
 * </ol>
 *
 * <p>…without re-signing. This producer implements the dance end-to-end.
 */
public final class EnvelopeProducer {

    /** ASCII bytes "CTP1" — file magic, unchanged from format 1. */
    public static final byte[] MAGIC = {0x43, 0x54, 0x50, 0x31};

    /** Format-2 content type — {@code CtpEnvelope} message. */
    public static final String CONTENT_TYPE_V2_ENVELOPE = "application/carvetrace.envelope.v2";

    private static final CBORFactory CBOR_FACTORY = new CBORFactory();

    static {
        if (Security.getProvider(BouncyCastleProvider.PROVIDER_NAME) == null) {
            Security.addProvider(new BouncyCastleProvider());
        }
    }

    /** A signer entry. */
    public record SignerEntry(
            String role, PrivateKey privateKey, byte[] signerId, long signedAtHlc) {
        public SignerEntry {
            Objects.requireNonNull(role, "role");
            Objects.requireNonNull(privateKey, "privateKey");
            Objects.requireNonNull(signerId, "signerId");
            if (signerId.length == 0) {
                throw new IllegalArgumentException("signerId must be non-empty");
            }
        }
    }

    /** Producer request. Mutable builder; pass to {@link #produce(Request)} once configured. */
    public static final class Request {
        public byte[] chainBytes;
        public List<X509Certificate> producerChain = List.of();
        public List<SignerEntry> signers = new ArrayList<>();
        public ThresholdPolicy thresholdPolicy;          // null → omitted
        public TrustModel trustModel;                    // null → omitted
        public TsaSigner tsa;                            // null → no TSA anchoring
    }

    /** Callback for TSA anchoring. */
    public interface TsaSigner {
        /**
         * Submit {@code messageImprint} (sha256 over the partial envelope per §2.2) and return
         * the DER bytes of the RFC 3161 {@code TimeStampToken}.
         */
        byte[] sign(byte[] messageImprint) throws IOException;
    }

    /** Production result: the assembled bytes + the inner envelope for inspection. */
    public record Output(byte[] ctpBytes, CtpEnvelope envelope) {}

    private EnvelopeProducer() {}

    /**
     * Run the producer end-to-end and return the {@code .ctp} bytes ready to write to disk.
     */
    public static Output produce(Request req) throws IOException, GeneralSecurityException {
        Objects.requireNonNull(req, "req");
        Objects.requireNonNull(req.chainBytes, "req.chainBytes");
        if (req.chainBytes.length == 0) {
            throw new IllegalArgumentException("chainBytes must be non-empty");
        }
        if (req.signers == null || req.signers.isEmpty()) {
            throw new IllegalArgumentException("at least one signer is required");
        }
        if (req.producerChain == null || req.producerChain.isEmpty()) {
            throw new IllegalArgumentException("producerChain must include at least the leaf");
        }
        // 1. Sign the chain bytes with every signer in order.
        List<Signature> signatures = new ArrayList<>(req.signers.size());
        for (SignerEntry s : req.signers) {
            byte[] sig = signEcdsa(s.privateKey(), req.chainBytes);
            signatures.add(
                    Signature.newBuilder()
                            .setSignerId(ByteString.copyFrom(s.signerId()))
                            .setSignatureValue(ByteString.copyFrom(sig))
                            .setSignerRole(s.role())
                            .setSignedAtHlc(s.signedAtHlc())
                            .build());
        }
        // 2. Build the cert chain proto.
        CertificateChain.Builder chainBuilder = CertificateChain.newBuilder();
        for (X509Certificate c : req.producerChain) {
            try {
                chainBuilder.addCertsDer(ByteString.copyFrom(c.getEncoded()));
            } catch (java.security.cert.CertificateEncodingException e) {
                throw new GeneralSecurityException(
                        "could not DER-encode producer cert: " + e.getMessage(), e);
            }
        }
        // 3. Assemble the partial envelope (without tsa_token + trust_model).
        CtpEnvelope.Builder envBuilder =
                CtpEnvelope.newBuilder()
                        .setMagic(ByteString.copyFrom(MAGIC))
                        .setFormatVersion(2)
                        .setChain(ByteString.copyFrom(req.chainBytes))
                        .addAllSignatures(signatures)
                        .setSignerChain(chainBuilder);
        if (req.thresholdPolicy != null) {
            envBuilder.setThresholdPolicy(req.thresholdPolicy);
        }
        // 4. If TSA anchoring enabled, compute the imprint over the partial envelope, call the
        // TSA, embed the token.
        if (req.tsa != null) {
            byte[] imprint = computeTsaMessageImprint(envBuilder.build());
            byte[] tokenDer = req.tsa.sign(imprint);
            envBuilder.setTsaToken(ByteString.copyFrom(tokenDer));
        }
        // 5. Finalise trust_model (this step is after TSA per §2.2 invariants).
        if (req.trustModel != null) {
            envBuilder.setTrustModel(req.trustModel);
        }
        CtpEnvelope envelope = envBuilder.build();

        // 6. Frame: magic + CBOR header + payload bytes.
        byte[] payload = envelope.toByteArray();
        byte[] payloadHash = sha256(payload);
        byte[] header = encodeCborHeader(payload.length, payloadHash);
        ByteArrayOutputStream out =
                new ByteArrayOutputStream(MAGIC.length + header.length + payload.length);
        out.write(MAGIC);
        out.write(header);
        out.write(payload);
        return new Output(out.toByteArray(), envelope);
    }

    /**
     * Compute the TSA messageImprint per CTP_EVIDENCE_DESIGN §2.2: SHA-256 of the deterministic
     * serialisation of the envelope with {@code tsa_token} and {@code trust_model} cleared.
     */
    public static byte[] computeTsaMessageImprint(CtpEnvelope env) throws IOException {
        CtpEnvelope cleared = env.toBuilder().clearTsaToken().clearTrustModel().build();
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        CodedOutputStream cos = CodedOutputStream.newInstance(baos);
        cos.useDeterministicSerialization();
        cleared.writeTo(cos);
        cos.flush();
        return sha256(baos.toByteArray());
    }

    /** ECDSA P-256 sign {@code preimage} (hashed internally by {@code SHA256withECDSA}). */
    private static byte[] signEcdsa(PrivateKey privateKey, byte[] preimage)
            throws GeneralSecurityException {
        java.security.Signature signer =
                java.security.Signature.getInstance(
                        "SHA256withECDSA", BouncyCastleProvider.PROVIDER_NAME);
        signer.initSign(privateKey);
        signer.update(preimage);
        return signer.sign();
    }

    private static byte[] sha256(byte[] in) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(in);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 must be available on every JRE", e);
        }
    }

    /** Build the canonical CBOR header per CTP_SPECIFICATION §3.2, content-type set to v2. */
    private static byte[] encodeCborHeader(int payloadLength, byte[] payloadHash)
            throws IOException {
        // Insert keys in alphabetical order so the CBOR output is canonical: alg, ct, enc, h, len,
        // v. CTP_SPECIFICATION §3.2 mandates canonical CBOR (RFC 8949 §4.2.1) but the in-place
        // verifier currently accepts any insertion order — we still emit canonical for
        // reproducibility.
        ByteArrayOutputStream out = new ByteArrayOutputStream(64);
        try (CBORGenerator gen = CBOR_FACTORY.createGenerator(out)) {
            gen.disable(JsonGenerator.Feature.AUTO_CLOSE_TARGET);
            gen.writeStartObject();
            gen.writeStringField("alg", "SHA256");
            gen.writeStringField("ct", CONTENT_TYPE_V2_ENVELOPE);
            gen.writeStringField("enc", "identity");
            gen.writeBinaryField("h", payloadHash);
            gen.writeNumberField("len", payloadLength);
            gen.writeNumberField("v", 1);
            gen.writeEndObject();
        }
        return out.toByteArray();
    }

    /**
     * Public convenience: read-only view of the spec-mandated header keys, for callers that want
     * to construct a header manually (tests). Returned list is alphabetically sorted.
     */
    public static List<String> headerKeys() {
        return Collections.unmodifiableList(List.of("alg", "ct", "enc", "h", "len", "v"));
    }
}
