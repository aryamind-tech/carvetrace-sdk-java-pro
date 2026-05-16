/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.pii.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import com.carvetrace.sdk.pii.EnvPseudonymKeyStore;
import com.carvetrace.sdk.pii.HmacPseudonymizer;
import com.carvetrace.sdk.pii.PII;
import com.carvetrace.sdk.pii.Pseudonymizer;
import java.util.Base64;
import java.util.Map;
import org.junit.jupiter.api.Test;

class PiiWalkerRecordTest {

    /** Mutable record-like class — PiiWalker is reflection-based; records are immutable so
     * we test with a class that has annotated fields. True record support is a v0.2 follow-up. */
    static class InferencePayload {
        @PII("subject_id") String subjectId;
        @PII("email") String email;
        String modelId;

        InferencePayload(String s, String e, String m) {
            this.subjectId = s; this.email = e; this.modelId = m;
        }
    }

    private Pseudonymizer p() {
        return new HmacPseudonymizer(new EnvPseudonymKeyStore("k", Map.of(
                "CARVETRACE_PII_KEY_K", Base64.getEncoder().encodeToString("0123456789abcdef0123456789abcdef".getBytes()))));
    }

    @Test
    void multiple_pii_fields_walked_in_one_pass() {
        InferencePayload pay = new InferencePayload("user-1", "alice@x.com", "model-v1");
        PiiWalker.apply(pay, p());
        assertNotEquals("user-1", pay.subjectId);
        assertNotEquals("alice@x.com", pay.email);
        assertEquals("model-v1", pay.modelId);  // not @PII
        // Both pseudonyms carry their respective category prefix
        assertTrue(pay.subjectId.startsWith("subject_id:"));
        assertTrue(pay.email.startsWith("email:"));
    }

    @Test
    void different_subjects_different_pseudonyms() {
        InferencePayload a = new InferencePayload("alice", "alice@x.com", "m");
        InferencePayload b = new InferencePayload("bob", "bob@x.com", "m");
        Pseudonymizer ps = p();
        PiiWalker.apply(a, ps);
        PiiWalker.apply(b, ps);
        assertNotEquals(a.subjectId, b.subjectId);
        assertNotEquals(a.email, b.email);
    }
}
