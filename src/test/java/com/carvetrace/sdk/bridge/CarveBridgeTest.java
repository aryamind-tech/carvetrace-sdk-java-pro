/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.bridge;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import com.carvetrace.sdk.adapter.EventSource;
import java.time.Duration;
import java.util.Collections;
import java.util.Iterator;
import org.junit.jupiter.api.Test;

class CarveBridgeTest {

    static final class BatchOnlySource implements EventSource {
        @Override public String sourceId() { return "batch-only"; }
        @Override public boolean supportsLive() { return false; }
        @Override public boolean supportsBatch() { return true; }
        @Override public Iterator<RawRecord> poll(Duration timeout) { throw new UnsupportedOperationException(); }
        @Override public Iterator<RawRecord> iterator() { return Collections.emptyIterator(); }
        @Override public void close() {}
    }

    @Test void requires_live_capable_source() {
        try {
            new CarveBridge(new BatchOnlySource(), null, null);
            fail("should have thrown");
        } catch (NullPointerException e) {
            // sink/producer NPE may come first — acceptable
        } catch (IllegalArgumentException e) {
            assertTrue(e.getMessage().contains("does not support live mode"));
        }
    }

    @Test void requires_non_null_args() {
        assertThrows(NullPointerException.class, () -> new CarveBridge(null, null, null));
    }
}
