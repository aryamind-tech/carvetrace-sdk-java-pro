/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 *
 * This file is part of CarveTrace commercial software.
 * Use is governed by the proprietary license at the repository root
 * (see LICENSE file). Commercial license terms apply.
 */
package com.carvetrace.sdk.oversight;

import com.carvetrace.protocol.event.EventHash;
import com.carvetrace.sdk.pro.producer.EventProducer;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Objects;

/**
 * Emits a {@code HumanOversightEvent} when a method annotated {@code @CarveOversight} completes.
 * The framework invokes this after the user's review method returns.
 *
 * <p>Article 12.2(d) compliance : cryptographic binding between the oversight event and the
 * inference event proves the reviewer saw + decided + signed.
 *
 * @since 0.2.0 (REPACKAGING.FULL step 22)
 */
public final class OversightEmitter {

    private final EventProducer producer;
    private static final String SCHEMA_TAG = "ai.oversight.review";

    public OversightEmitter(EventProducer producer) {
        this.producer = Objects.requireNonNull(producer, "producer");
    }

    /**
     * Emit a HumanOversightEvent. The chain envelope's signature binds the producer's identity ;
     * the {@code reviewerSignature} parameter is the reviewer's personal ECDSA signature over
     * the canonical preimage (inference_event_hash || action || override_decision || rationale ||
     * reviewed_hlc).
     */
    public EventHash emit(EventHash inferenceEventHash, String reviewerId, String action,
                          String overrideDecision, String rationale,
                          byte[] reviewerKeyFingerprint, byte[] reviewerSignature) throws IOException {
        long now = System.currentTimeMillis();
        StringBuilder sb = new StringBuilder();
        sb.append("inference_event_hash=").append(inferenceEventHash.toHex()).append('\n');
        sb.append("reviewer_id=").append(reviewerId).append('\n');  // application is expected to pseudonymize
        sb.append("action=").append(action).append('\n');
        if (overrideDecision != null && !overrideDecision.isEmpty()) {
            sb.append("override_decision=").append(overrideDecision).append('\n');
        }
        sb.append("rationale=").append(rationale == null ? "" : rationale).append('\n');
        sb.append("reviewed_hlc=").append(now).append('\n');
        sb.append("reviewer_key_fingerprint=").append(toHex(reviewerKeyFingerprint)).append('\n');
        sb.append("reviewer_signature=").append(toHex(reviewerSignature)).append('\n');
        return producer.write()
                .payload(sb.toString().getBytes(StandardCharsets.UTF_8))
                .eventType(SCHEMA_TAG)
                .intendedAfter(inferenceEventHash)
                .send()
                .hash();
    }

    private static String toHex(byte[] b) {
        if (b == null) return "";
        StringBuilder sb = new StringBuilder(b.length * 2);
        for (byte x : b) sb.append(String.format("%02x", x & 0xff));
        return sb.toString();
    }
}
