/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.pii.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import com.carvetrace.sdk.pii.EnvPseudonymKeyStore;
import com.carvetrace.sdk.pii.HmacPseudonymizer;
import com.carvetrace.sdk.pii.PII;
import com.carvetrace.sdk.pii.Pseudonymizer;
import java.util.Base64;
import java.util.Map;
import org.junit.jupiter.api.Test;

class PiiWalkerTest {

    private static final byte[] KEY = "0123456789abcdef0123456789abcdef".getBytes();

    private Pseudonymizer p() {
        return new HmacPseudonymizer(new EnvPseudonymKeyStore("k", Map.of(
                "CARVETRACE_PII_KEY_K", Base64.getEncoder().encodeToString(KEY))));
    }

    static class Inference {
        String modelId;
        @PII("subject_id") String subjectId;
        @PII("email") String email;
        String publicReason;
    }

    @Test void only_pii_fields_pseudonymized() {
        Inference inf = new Inference();
        inf.modelId = "model-v1";
        inf.subjectId = "user-12345";
        inf.email = "alice@example.com";
        inf.publicReason = "approved";

        PiiWalker.apply(inf, p());

        assertEquals("model-v1", inf.modelId, "non-PII field unchanged");
        assertEquals("approved", inf.publicReason, "non-PII field unchanged");
        assertNotEquals("user-12345", inf.subjectId, "PII field pseudonymized");
        assertNotEquals("alice@example.com", inf.email, "PII field pseudonymized");
        assertTrue(inf.subjectId.startsWith("subject_id:"));
        assertTrue(inf.email.startsWith("email:"));
    }

    @Test void deterministic_across_invocations() {
        Inference a = new Inference();
        a.subjectId = "u1";
        Inference b = new Inference();
        b.subjectId = "u1";
        Pseudonymizer ps = p();
        PiiWalker.apply(a, ps);
        PiiWalker.apply(b, ps);
        assertEquals(a.subjectId, b.subjectId);
    }

    @Test void null_pii_field_skipped() {
        Inference inf = new Inference();
        inf.subjectId = null;
        PiiWalker.apply(inf, p());
        assertNull(inf.subjectId);
    }

    @Test void payload_with_no_pii_unchanged() {
        Inference inf = new Inference();
        inf.modelId = "m";
        inf.publicReason = "r";
        PiiWalker.apply(inf, p());
        assertEquals("m", inf.modelId);
        assertEquals("r", inf.publicReason);
    }
}
