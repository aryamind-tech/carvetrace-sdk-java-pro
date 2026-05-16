/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.oversight;

import static org.junit.jupiter.api.Assertions.assertThrows;
import org.junit.jupiter.api.Test;

class OversightEmitterTest {

    @Test void emitter_construct_requires_producer() {
        assertThrows(NullPointerException.class, () -> new OversightEmitter(null));
    }
}
