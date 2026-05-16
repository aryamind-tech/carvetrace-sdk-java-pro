/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.pro.lifecycle;

import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import org.junit.jupiter.api.Test;

class LifecycleApiImplTest {

    @Test
    void lifecycle_producer_id_derivation() {
        // T14: lifecycle chain is /lifecycle/{producerId}
        String result = LifecycleApiImpl.lifecycleProducerIdFor("payments");
        assertNotNull(result);
        assertNotEquals("payments", result, "lifecycle id differs from data id");
    }

    @Test
    void constructor_rejects_null_data_context() {
        assertThrows(NullPointerException.class, () -> new LifecycleApiImpl(null, null));
    }
}
