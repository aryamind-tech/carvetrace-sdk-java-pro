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
package com.carvetrace.sdk.packager;

import com.google.protobuf.ByteString;
import com.carvetrace.verify.MerkleTree;
import com.carvetrace.verify.gen.CtpFileWriter;
import com.carvetrace.verify.spec.ChainProof;
import com.carvetrace.verify.spec.CtpWitnessProof;
import com.carvetrace.verify.spec.ProducerIdentity;
import com.carvetrace.verify.spec.ProofSubject;
import com.carvetrace.verify.spec.SchemaRegistry;
import com.carvetrace.verify.spec.VerificationResult;
import com.carvetrace.verify.spec.VerificationStatus;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.Signature;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Cryptographic core of Carvetrace Witness. Receives {@link RawEvent}s from an {@link EventSource},
 * batches them into rotation windows, and on each rotation builds a complete {@link
 * CtpWitnessProof} that it signs with the configured {@link WitnessIdentity} and writes via the
 * configured {@link CarvePackagerWriter}.
 *
 * <h2>Threading</h2>
 *
 * <p>{@link #onEvent} and {@link #onRotationTimer} are mutually exclusive: both synchronize on
 * {@code this}, so the time-based scheduler thread cannot interleave with the polling thread. One
 * pipeline instance per server process.
 *
 * <h2>Chain semantics (file-to-file)</h2>
 *
 * <p>Each rotated file declares {@code subject.from_hash} = previous file's Merkle root (or 32 zero
 * bytes for the first file in a deployment) and {@code subject.to_hash} = the new file's Merkle
 * root. Verifiers walk the chain by checking that file {@code N+1}'s {@code from_hash} equals file
 * {@code N}'s {@code to_hash}. The signature over fields 1–8 binds both endpoints, so the chain is
 * tamper-evident at file granularity.
 *
 * <p>Per SPEC_DECISIONS.md D26 the v1 schema's {@code merkle_paths[0]} is empty for the full-audit
 * base case; the cryptographic anchor is the signature, not a leaf-to-anchor walk.
 *
 * <h2>Dual payload mode (PM.01, spec v2.4)</h2>
 *
 * <p>Witness is transparent to inline vs by-reference payloads. The pipeline computes leaf hashes
 * over {@link RawEvent#payload()} bytes regardless of mode — by-reference payloads (canonical
 * encoding of {@code ContentRef} prefixed with {@code "OCR1"}) hash identically to inline payloads.
 * The chain integrity guarantee covers the URI/hash/size/type tuple just as it covers raw
 * application bytes.
 *
 * <p>Witness does NOT perform full content verification: that would require fetching customer
 * storage, which is out of scope for the witness wedge. Operators who want continuous content
 * verification run {@code carvetrace-verify verify-content} on a schedule against the same source stream
 * Witness consumes (PM.01 §6).
 */
public final class CarvePackager implements AutoCloseable {

    private static final Logger LOG = LoggerFactory.getLogger(CarvePackager.class);
    private static final String CHAIN_ALGORITHM = "SHA256";
    private static final int OWP_VERSION_PACKED = 1 << 16; // v1.0.0
    private static final int HASH_LENGTH = 32;

    private final WitnessIdentity identity;
    private final CarvePackagerWriter writer;
    private final RotationPolicy rotation;
    private final OffsetCommitCallback offsetCommitCallback;
    private final EventChainBuilder chain;
    private final String log;
    private final AtomicLong hlcCounter = new AtomicLong(0);

    private final List<byte[]> currentLeaves = new ArrayList<>();
    private final List<String> currentBufferSourcePositions = new ArrayList<>();
    private long currentBufferStartHlc = -1L;
    private long currentBufferEndHlc = -1L;
    private long currentBufferStartTimeMs = -1L;
    private long currentBufferSizeBytes = 0L;
    // v0.2.12 — TsaAnchorSummary buffer drained into ChainProof.tsa_anchors at the next rotate.
    // Producer applications call recordTsaAnchor(...) when they explicitly emit an anchor event
    // via TsaAnchorChainEmitter so the packager knows which seqs are anchors without payload-
    // sniffing. F4 prep — the closure of the cross-impl 18-fixture regen depends on this surface
    // existing (the fixtures need .ctp files that DO carry summaries to exercise the verifier
    // side).
    private final List<com.carvetrace.verify.spec.TsaAnchorSummary> pendingAnchorSummaries =
            new ArrayList<>();

    public CarvePackager(
            WitnessIdentity identity,
            CarvePackagerWriter writer,
            RotationPolicy rotation,
            String log,
            OffsetCommitCallback offsetCommitCallback) {
        this.identity = Objects.requireNonNull(identity, "identity");
        this.writer = Objects.requireNonNull(writer, "writer");
        this.rotation = Objects.requireNonNull(rotation, "rotation");
        this.log = Objects.requireNonNull(log, "log");
        this.offsetCommitCallback =
                offsetCommitCallback == null ? upToHlc -> {} : offsetCommitCallback;
        this.chain = new EventChainBuilder(identity);
    }

    /** Invoked by the {@link EventSource} polling thread per raw event. */
    public synchronized void onEvent(RawEvent rawEvent) {
        Objects.requireNonNull(rawEvent, "rawEvent");
        long hlc = hlcCounter.incrementAndGet();
        byte[] leaf = EventChainBuilder.leafHashFor(rawEvent.payload());
        currentLeaves.add(leaf);
        currentBufferSourcePositions.add(rawEvent.sourcePosition());
        currentBufferSizeBytes += rawEvent.payload().length;
        currentBufferEndHlc = hlc;
        if (currentBufferStartHlc < 0) {
            currentBufferStartHlc = hlc;
            currentBufferStartTimeMs = System.currentTimeMillis();
        }
        if (shouldRotate()) {
            rotate();
        }
    }

    /** Time-based rotation tick. Safe no-op when the buffer is empty. */
    public synchronized void onRotationTimer() {
        if (currentLeaves.isEmpty()) {
            return;
        }
        if (rotation.hasInterval() && elapsedMs() >= rotation.interval().toMillis()) {
            rotate();
        }
    }

    /** Force a rotation now. */
    public synchronized void forceRotate() {
        if (!currentLeaves.isEmpty()) {
            rotate();
        }
    }

    /**
     * v0.2.12 — record a {@link com.carvetrace.verify.spec.TsaAnchorSummary} for inclusion in
     * the next rotation's {@code ChainProof.tsa_anchors} field. Producer applications call this
     * immediately after writing an in-chain anchor event (typically via {@code
     * TsaAnchorChainEmitter.emit()}) so the packager can surface the anchor in the exported
     * {@code .ctp} without payload-sniffing.
     *
     * <p>The buffer is drained — and cleared — by the next rotate. If a rotate happens before
     * any anchors are recorded, the emitted {@code ChainProof.tsa_anchors} list is empty (which
     * is valid per the proto schema).
     */
    public synchronized void recordTsaAnchor(
            com.carvetrace.verify.spec.TsaAnchorSummary summary) {
        Objects.requireNonNull(summary, "summary");
        pendingAnchorSummaries.add(summary);
    }

    /**
     * v0.2.12 — accessor for the currently-buffered anchor summaries (cleared on the next
     * rotate). Test-visible.
     */
    synchronized java.util.List<com.carvetrace.verify.spec.TsaAnchorSummary>
            pendingTsaAnchorSummaries() {
        return java.util.List.copyOf(pendingAnchorSummaries);
    }

    @Override
    public synchronized void close() {
        forceRotate();
        try {
            writer.close();
        } catch (IOException e) {
            LOG.warn("CarvePackagerWriter close raised", e);
        }
    }

    private boolean shouldRotate() {
        if (rotation.hasCountBound() && currentLeaves.size() >= rotation.maxEventCount()) {
            return true;
        }
        if (rotation.hasSizeBound() && currentBufferSizeBytes >= rotation.maxSizeBytes()) {
            return true;
        }
        if (rotation.hasInterval() && elapsedMs() >= rotation.interval().toMillis()) {
            return true;
        }
        return false;
    }

    private long elapsedMs() {
        return currentBufferStartTimeMs < 0
                ? 0L
                : System.currentTimeMillis() - currentBufferStartTimeMs;
    }

    private void rotate() {
        byte[] root = MerkleTree.computeRoot(currentLeaves);
        byte[] fromHash = chain.lastTerminalHash();
        long fromHlc = currentBufferStartHlc;
        long toHlc = currentBufferEndHlc;
        int eventCount = currentLeaves.size();

        CtpWitnessProof signedProof =
                buildAndSignProof(fromHash, root, fromHlc, toHlc, eventCount);
        byte[] owpBytes;
        try {
            owpBytes = CtpFileWriter.encode(signedProof);
        } catch (IOException e) {
            throw new CarvePackagerException("CtpFileWriter.encode failed", e);
        }
        String key = buildOutputKey(fromHlc, toHlc);
        try {
            writer.write(key, owpBytes);
        } catch (IOException e) {
            throw new CarvePackagerException("Failed to write .ctp at " + key, e);
        }

        chain.markRotation(root);
        offsetCommitCallback.onDurableWrite(toHlc);
        LOG.info(
                "rotated .ctp file: key={}, events={}, fromHlc={}, toHlc={}",
                key,
                eventCount,
                fromHlc,
                toHlc);

        currentLeaves.clear();
        currentBufferSourcePositions.clear();
        currentBufferSizeBytes = 0L;
        currentBufferStartHlc = -1L;
        currentBufferEndHlc = -1L;
        currentBufferStartTimeMs = -1L;
    }

    private CtpWitnessProof buildAndSignProof(
            byte[] fromHash, byte[] toHash, long fromHlc, long toHlc, int eventCount) {
        ProofSubject subject =
                ProofSubject.newBuilder()
                        .setLog(log)
                        .setProducerId(identity.instanceId())
                        .setEventCount(eventCount)
                        .setFromHash(ByteString.copyFrom(fromHash))
                        .setToHash(ByteString.copyFrom(toHash))
                        .setFromHlc(fromHlc)
                        .setToHlc(toHlc)
                        .build();
        // D43.9 — External Mode is single-segment in v0.1.0. Multi-segment Merkle is Native
        // Mode (NativeProofGenerator) only; bringing it to the witness-side requires per-segment
        // tree maintenance over the streaming event source (Kafka, S3, etc.) and is post-MVP,
        // customer-driven. Anchors here are chain hashes, NOT segment roots — verifier handles
        // both encodings. See carvetrace/docs/SPEC_DECISIONS.md D43.9.
        // v0.2.12 — drain any TsaAnchorSummary entries the producer recorded since the last
        // rotate so the .ctp surfaces them at the index level. The summaries cover the events
        // INSIDE this rotation window ; the producer is expected to recordTsaAnchor(...) for
        // each anchor it emits via TsaAnchorChainEmitter between rotates.
        ChainProof.Builder chainProofBuilder =
                ChainProof.newBuilder()
                        .addAnchors(ByteString.copyFrom(fromHash))
                        .addAnchors(ByteString.copyFrom(toHash))
                        .addMerklePaths(ByteString.EMPTY)
                        .setAlgorithm(CHAIN_ALGORITHM)
                        .setFullAudit(Arrays.equals(fromHash, new byte[HASH_LENGTH]));
        for (com.carvetrace.verify.spec.TsaAnchorSummary summary : pendingAnchorSummaries) {
            chainProofBuilder.addTsaAnchors(summary);
        }
        pendingAnchorSummaries.clear();
        ChainProof chainProof = chainProofBuilder.build();
        ProducerIdentity producer = buildProducerIdentity();
        VerificationResult verification =
                VerificationResult.newBuilder()
                        .setIntegrity(VerificationStatus.VERIFIED)
                        .setOrdering(VerificationStatus.VERIFIED)
                        .setAuthenticity(VerificationStatus.VERIFIED)
                        .setCompleteness(VerificationStatus.VERIFIED)
                        .setSummary("External Mode: Carvetrace Witness self-attested clean proof")
                        .build();
        CtpWitnessProof unsigned =
                CtpWitnessProof.newBuilder()
                        .setVersion(OWP_VERSION_PACKED)
                        .setGeneratedAtHlc(toHlc)
                        .setSubject(subject)
                        .setChainProof(chainProof)
                        .setProducer(producer)
                        .setVerification(verification)
                        .setSchemas(SchemaRegistry.getDefaultInstance())
                        .build();

        byte[] signature;
        try {
            Signature s = Signature.getInstance("SHA256withECDSA");
            s.initSign(identity.signingKey());
            s.update(unsigned.toByteArray());
            signature = s.sign();
        } catch (GeneralSecurityException e) {
            throw new CarvePackagerException("ECDSA P-256 signing failed", e);
        }
        return unsigned.toBuilder().setProofSignature(ByteString.copyFrom(signature)).build();
    }

    private ProducerIdentity buildProducerIdentity() {
        byte[] spkiDer = identity.verifyingKey().getEncoded();
        if (spkiDer == null) {
            throw new CarvePackagerException(
                    "verifyingKey does not export X.509 SubjectPublicKeyInfo (algorithm "
                            + identity.verifyingKey().getAlgorithm()
                            + ")");
        }
        byte[] fingerprint;
        try {
            fingerprint = MessageDigest.getInstance("SHA-256").digest(spkiDer);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 must be available", e);
        }
        return ProducerIdentity.newBuilder()
                .setPublicKeyPem(ByteString.copyFrom(pemEncode(spkiDer)))
                .setKeyFingerprint(HexFormat.of().formatHex(fingerprint))
                .setValidFromHlc(0L)
                .build();
    }

    private static byte[] pemEncode(byte[] spkiDer) {
        StringBuilder sb = new StringBuilder();
        sb.append("-----BEGIN PUBLIC KEY-----\n");
        String b64 = Base64.getEncoder().encodeToString(spkiDer);
        for (int i = 0; i < b64.length(); i += 64) {
            sb.append(b64, i, Math.min(i + 64, b64.length())).append('\n');
        }
        sb.append("-----END PUBLIC KEY-----\n");
        return sb.toString().getBytes(StandardCharsets.US_ASCII);
    }

    /** Output key shape: {@code witness/<instance>/<yyyy>/<MM>/<dd>/from-<hlc>-to-<hlc>.ctp}. */
    private String buildOutputKey(long fromHlc, long toHlc) {
        Instant nowDay =
                Instant.ofEpochMilli(System.currentTimeMillis()).truncatedTo(ChronoUnit.DAYS);
        String date =
                DateTimeFormatter.ISO_LOCAL_DATE
                        .withLocale(Locale.ROOT)
                        .withZone(ZoneOffset.UTC)
                        .format(nowDay);
        String[] parts = date.split("-");
        return String.format(
                Locale.ROOT,
                "witness/%s/%s/%s/%s/from-%d-to-%d.ctp",
                identity.instanceId(),
                parts[0],
                parts[1],
                parts[2],
                fromHlc,
                toHlc);
    }

    /** Notified after each {@code .ctp} file is durably written. */
    @FunctionalInterface
    public interface OffsetCommitCallback {
        void onDurableWrite(long upToHlc);
    }

    /** Visible for tests. */
    EventChainBuilder chain() {
        return chain;
    }

    /** Visible for tests / metrics. */
    public synchronized int currentBufferSize() {
        return currentLeaves.size();
    }
}
