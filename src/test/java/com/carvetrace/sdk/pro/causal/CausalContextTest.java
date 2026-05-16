/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.pro.causal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import com.carvetrace.protocol.event.EventHash;
import java.util.List;
import org.junit.jupiter.api.Test;

class CausalContextTest {

    private EventHash hash(byte b) {
        byte[] x = new byte[32]; x[0] = b;
        return new EventHash(x);
    }

    @Test
    void no_context_returns_empty_list() {
        assertFalse(CausalContext.isInCausalContext());
        assertEquals(List.of(), CausalContext.currentCausalHashes());
    }

    @Test
    void run_with_single_hash_binds_for_action() {
        EventHash h = hash((byte) 1);
        CausalContext.runWithCausalContext(h, () -> {
            assertTrue(CausalContext.isInCausalContext());
            assertEquals(List.of(h), CausalContext.currentCausalHashes());
        });
        assertFalse(CausalContext.isInCausalContext(),
                "context unbound outside the runnable");
    }

    @Test
    void run_with_list_binds_all_hashes() {
        EventHash a = hash((byte) 1);
        EventHash b = hash((byte) 2);
        CausalContext.runWithCausalContext(List.of(a, b), () -> {
            assertEquals(List.of(a, b), CausalContext.currentCausalHashes());
        });
    }

    @Test
    void nested_scopes_accumulate() {
        EventHash a = hash((byte) 1);
        EventHash b = hash((byte) 2);
        CausalContext.runWithCausalContext(a, () -> {
            assertEquals(List.of(a), CausalContext.currentCausalHashes());
            CausalContext.runWithCausalContext(b, () -> {
                assertEquals(List.of(a, b), CausalContext.currentCausalHashes(),
                        "inner scope accumulates outer + new hashes");
            });
            // After inner scope returns, only outer hashes remain
            assertEquals(List.of(a), CausalContext.currentCausalHashes());
        });
    }

    @Test
    void duplicate_hashes_deduped_in_scope() {
        EventHash a = hash((byte) 1);
        CausalContext.runWithCausalContext(a, () -> {
            CausalContext.runWithCausalContext(a, () -> {
                // a re-bound in inner scope — should not duplicate
                assertEquals(List.of(a), CausalContext.currentCausalHashes());
            });
        });
    }
}
