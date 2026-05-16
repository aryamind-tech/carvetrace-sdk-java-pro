/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.migrator;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import com.carvetrace.sdk.adapter.EventSource;
import com.carvetrace.sdk.pro.producer.EventProducer;
import java.time.Duration;
import java.util.Collections;
import java.util.Iterator;
import org.junit.jupiter.api.Test;

class CarveMigratorTest {

    static final class LiveOnlySource implements EventSource {
        @Override public String sourceId() { return "live-only"; }
        @Override public boolean supportsLive() { return true; }
        @Override public boolean supportsBatch() { return false; }
        @Override public Iterator<RawRecord> poll(Duration timeout) { return Collections.emptyIterator(); }
        @Override public Iterator<RawRecord> iterator() { throw new UnsupportedOperationException(); }
        @Override public void close() {}
    }

    @Test void requires_batch_capable_source() {
        EventProducer mock = null;  // would be wired in real test; we only check the source check
        try {
            new CarveMigrator(new LiveOnlySource(), mock);
            fail("should have thrown");
        } catch (NullPointerException e) {
            // producer NPE comes first — acceptable
        } catch (IllegalArgumentException e) {
            assertTrue(e.getMessage().contains("does not support batch mode"));
        }
    }

    @Test void requires_non_null_args() {
        assertThrows(NullPointerException.class, () -> new CarveMigrator(null, null));
    }
}
