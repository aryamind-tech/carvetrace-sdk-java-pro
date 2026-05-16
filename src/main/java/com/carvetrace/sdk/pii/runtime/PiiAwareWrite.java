/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 *
 * This file is part of CarveTrace commercial software.
 * Use is governed by the proprietary license at the repository root
 * (see LICENSE file). Commercial license terms apply.
 */
package com.carvetrace.sdk.pii.runtime;

import com.carvetrace.sdk.pii.Pseudonymizer;
import java.util.Objects;

/**
 * Producer-time helper that applies the configured {@link Pseudonymizer} to a payload object's
 * {@code @PII}-annotated fields BEFORE the application calls
 * {@code producer.write().payload(...)}.
 *
 * <p>Pattern :
 * <pre>{@code
 * AiInferenceEvent payload = buildInference(...);
 * PiiAwareWrite.apply(payload, pseudonymizer);
 * producer.write().payload(payload.toByteArray()).send();
 * }</pre>
 *
 * <p>Round 2 amendment : opt-in per field via the {@link com.carvetrace.sdk.pii.PII} annotation.
 *
 * @since 0.2.0 (REPACKAGING.FULL step 26)
 */
public final class PiiAwareWrite {

    private final Pseudonymizer pseudonymizer;

    public PiiAwareWrite(Pseudonymizer pseudonymizer) {
        this.pseudonymizer = Objects.requireNonNull(pseudonymizer, "pseudonymizer");
    }

    /** Mutates {@code payload} in place, replacing every {@code @PII}-annotated String with its pseudonym. */
    public <T> T applyTo(T payload) {
        Objects.requireNonNull(payload, "payload");
        PiiWalker.apply(payload, pseudonymizer);
        return payload;
    }

    /** Static convenience identical to {@link PiiWalker#apply(Object, Pseudonymizer)}. */
    public static <T> T apply(T payload, Pseudonymizer pseudonymizer) {
        PiiWalker.apply(payload, pseudonymizer);
        return payload;
    }
}
