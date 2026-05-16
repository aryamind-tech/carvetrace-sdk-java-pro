/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.session;

import static org.junit.jupiter.api.Assertions.assertThrows;
import java.util.Map;
import org.junit.jupiter.api.Test;

class CarveSessionTest {

    @Test
    void start_requires_non_null_producer() {
        assertThrows(NullPointerException.class, () ->
                CarveSession.start(null, "s1", Map.of()));
    }

    @Test
    void start_requires_non_null_session_id() {
        assertThrows(NullPointerException.class, () ->
                CarveSession.start(null, null, Map.of()));
    }
}
