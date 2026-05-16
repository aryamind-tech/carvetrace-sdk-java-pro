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

import java.security.PrivateKey;
import java.security.PublicKey;
import java.util.Objects;

/**
 * Identity of a Witness instance. Used to sign each emitted {@code .ctp} file.
 *
 * @param instanceId stable, human-readable identifier for the deployment (e.g. {@code
 *     "witness-prod-eu-1"}); also surfaces in {@code ProofSubject.producer_id}.
 * @param signingKey ECDSA P-256 private key used by the proof generator to sign the canonical
 *     fields 1–8 of {@code CtpWitnessProof}.
 * @param verifyingKey corresponding public key — used at proof-build time to fill {@code
 *     ProducerIdentity.public_key_pem} so verifiers can recompute the fingerprint without an
 *     out-of-band key lookup.
 */
public record WitnessIdentity(String instanceId, PrivateKey signingKey, PublicKey verifyingKey) {

    public WitnessIdentity {
        Objects.requireNonNull(instanceId, "instanceId");
        Objects.requireNonNull(signingKey, "signingKey");
        Objects.requireNonNull(verifyingKey, "verifyingKey");
        if (instanceId.isBlank()) {
            throw new IllegalArgumentException("instanceId must not be blank");
        }
    }
}
