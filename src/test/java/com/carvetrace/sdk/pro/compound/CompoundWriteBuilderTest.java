/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.pro.compound;

import static org.junit.jupiter.api.Assertions.assertThrows;
import org.junit.jupiter.api.Test;

class CompoundWriteBuilderTest {

    @Test
    void null_producer_rejected() {
        assertThrows(NullPointerException.class, () -> new CompoundWriteBuilder(null));
    }
}
