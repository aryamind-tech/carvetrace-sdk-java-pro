/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 *
 * This file is part of CarveTrace commercial software.
 * Use is governed by the proprietary license at the repository root
 * (see LICENSE file). Commercial license terms apply.
 */
package com.carvetrace.sdk.pii.runtime;

import com.carvetrace.sdk.pii.PII;
import com.carvetrace.sdk.pii.Pseudonymizer;
import java.lang.reflect.Field;
import java.util.Objects;

/**
 * Runtime walker that scans a payload object reflectively, finds every field (or record
 * component) annotated {@link PII}, and replaces the value with the configured {@link
 * Pseudonymizer}'s output BEFORE the SDK serialises the payload.
 *
 * <p>Integration point : the SDK's {@code WriteRequestBuilder} invokes {@link
 * #apply(Object, Pseudonymizer)} on the application's payload object before computing the
 * canonical preimage. The chain therefore stores ONLY pseudonyms ; the original PII never
 * reaches the chain.
 *
 * <h2>Status</h2>
 *
 * <p>SCAFFOLD : reflection-based field walker shape in place. Generated-codec fast path and
 * Spring auto-config integration deferred to a focused follow-up.
 *
 * @since 0.2.0 (REPACKAGING.FULL step 26 — scaffolded)
 */
public final class PiiWalker {

    private PiiWalker() {}

    /**
     * Walk {@code payload}'s fields reflectively. For each {@link PII}-annotated field whose
     * runtime value is a non-null {@link String}, replace it with {@code
     * pseudonymizer.pseudonymize(category, plaintext)}.
     *
     * <p>SCAFFOLD : non-String fields, nested objects, and collections are NOT yet handled.
     * The production walker will recursively descend into record components and List/Map
     * fields ; v0 covers the flat-String case which is dominant for AI inference / oversight
     * payloads.
     */
    public static void apply(Object payload, Pseudonymizer pseudonymizer) {
        Objects.requireNonNull(payload, "payload");
        Objects.requireNonNull(pseudonymizer, "pseudonymizer");
        Class<?> type = payload.getClass();
        for (Field field : type.getDeclaredFields()) {
            PII pii = field.getAnnotation(PII.class);
            if (pii == null) {
                continue;
            }
            if (field.getType() != String.class) {
                // SCAFFOLD: non-String @PII fields require a per-type strategy; not v0.
                continue;
            }
            try {
                field.setAccessible(true);
                String plaintext = (String) field.get(payload);
                if (plaintext == null) {
                    continue;
                }
                String pseudonym = pseudonymizer.pseudonymize(pii.value(), plaintext);
                field.set(payload, pseudonym);
            } catch (IllegalAccessException e) {
                throw new IllegalStateException(
                        "PII walker cannot access field " + field.getName(), e);
            }
        }
    }
}
