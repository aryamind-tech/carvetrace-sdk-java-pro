/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.retention;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import com.carvetrace.protocol.event.CarveEvent;
import com.carvetrace.protocol.event.EventHash;
import com.carvetrace.sdk.adapter.EventSink;
import com.carvetrace.sdk.adapter.EventSource;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import org.junit.jupiter.api.Test;

class CarveRetentionWithDeleteTest {

    static final class InMemorySource implements EventSource {
        private final List<RawRecord> records;
        InMemorySource(List<RawRecord> records) { this.records = records; }
        @Override public String sourceId() { return "in-memory"; }
        @Override public boolean supportsLive() { return false; }
        @Override public boolean supportsBatch() { return true; }
        @Override public Iterator<RawRecord> poll(Duration timeout) { throw new UnsupportedOperationException(); }
        @Override public Iterator<RawRecord> iterator() { return records.iterator(); }
        @Override public void close() {}
    }

    /** Sink that supports delete. */
    static final class DeletingSink implements EventSink {
        final List<EventHash> deletes = new ArrayList<>();
        @Override public String sinkId() { return "deleting-sink"; }
        @Override public void write(CarveEvent event) {}
        @Override public void flush() {}
        @Override public boolean supportsDelete() { return true; }
        @Override public void delete(List<EventHash> hashes) { deletes.addAll(hashes); }
        @Override public void close() {}
    }

    /** Sink that does NOT support delete. */
    static final class ImmutableSink implements EventSink {
        @Override public String sinkId() { return "immutable"; }
        @Override public void write(CarveEvent event) {}
        @Override public void flush() {}
        @Override public boolean supportsDelete() { return false; }
        @Override public void close() {}
    }

    @Test
    void delete_requires_primary_sink() {
        InMemorySource src = new InMemorySource(List.of());
        DeletingSink archive = new DeletingSink();
        assertThrows(IllegalArgumentException.class, () ->
                CarveRetention.builder()
                        .source(src)
                        .archiveSink(archive)
                        .policy(RetentionPolicy.olderThan(Duration.ofDays(1)))
                        .deleteFromPrimary(true)  // but no primarySink set
                        .build());
    }

    @Test
    void delete_requires_primary_sink_to_support_delete() {
        InMemorySource src = new InMemorySource(List.of());
        DeletingSink archive = new DeletingSink();
        ImmutableSink primary = new ImmutableSink();
        assertThrows(IllegalArgumentException.class, () ->
                CarveRetention.builder()
                        .source(src)
                        .archiveSink(archive)
                        .primarySink(primary)
                        .policy(RetentionPolicy.olderThan(Duration.ofDays(1)))
                        .deleteFromPrimary(true)
                        .build());
    }

    @Test
    void delete_off_by_default_doesnt_require_primary() {
        InMemorySource src = new InMemorySource(List.of());
        DeletingSink archive = new DeletingSink();
        assertDoesNotThrow(() ->
                CarveRetention.builder()
                        .source(src)
                        .archiveSink(archive)
                        .policy(RetentionPolicy.olderThan(Duration.ofDays(1)))
                        .build());
    }
}
