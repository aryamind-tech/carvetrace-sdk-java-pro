/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.packager.resilience;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

class WitnessMetricsTest {

    @Test
    void noop_metrics_does_nothing() {
        WitnessMetrics m = WitnessMetrics.noop();
        m.increment("carvetrace_witness_kafka_poll_retries_total");
        m.increment("carvetrace_witness_s3_write_failures_total");
        // No-throw is the contract; noop is for testing/local
        assertNotNull(m);
    }

    @Test
    void custom_metrics_can_be_implemented() {
        Map<String, Integer> counts = new HashMap<>();
        WitnessMetrics m = name -> counts.merge(name, 1, Integer::sum);
        m.increment("foo");
        m.increment("foo");
        m.increment("bar");
        assertEquals(2, counts.get("foo"));
        assertEquals(1, counts.get("bar"));
    }
}
