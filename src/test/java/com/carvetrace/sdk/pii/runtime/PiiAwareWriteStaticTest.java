/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.pii.runtime;

import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import com.carvetrace.sdk.pii.EnvPseudonymKeyStore;
import com.carvetrace.sdk.pii.HmacPseudonymizer;
import com.carvetrace.sdk.pii.PII;
import com.carvetrace.sdk.pii.Pseudonymizer;
import java.util.Base64;
import java.util.Map;
import org.junit.jupiter.api.Test;

class PiiAwareWriteStaticTest {

    static class Subject {
        @PII("subject_id") String subjectId;
        Subject(String s) { this.subjectId = s; }
    }

    private Pseudonymizer p() {
        byte[] key = "0123456789abcdef0123456789abcdef".getBytes();
        return new HmacPseudonymizer(new EnvPseudonymKeyStore("k", Map.of(
                "CARVETRACE_PII_KEY_K", Base64.getEncoder().encodeToString(key))));
    }

    @Test
    void static_apply_mutates_payload() {
        Subject s = new Subject("user-12345");
        Subject returned = PiiAwareWrite.apply(s, p());
        assertSame(s, returned, "static apply returns the same instance");
        assertNotEquals("user-12345", s.subjectId);
    }

    @Test
    void instance_apply_to_mutates_payload() {
        Subject s = new Subject("user-67890");
        PiiAwareWrite w = new PiiAwareWrite(p());
        Subject returned = w.applyTo(s);
        assertSame(s, returned);
        assertNotEquals("user-67890", s.subjectId);
    }

    @Test
    void null_payload_rejected() {
        PiiAwareWrite w = new PiiAwareWrite(p());
        assertThrows(NullPointerException.class, () -> w.applyTo(null));
    }

    @Test
    void null_pseudonymizer_rejected() {
        assertThrows(NullPointerException.class, () -> new PiiAwareWrite(null));
        assertThrows(NullPointerException.class, () -> PiiAwareWrite.apply(new Subject("x"), null));
    }
}
