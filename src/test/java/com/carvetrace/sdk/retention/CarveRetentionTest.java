/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.retention;

import static org.junit.jupiter.api.Assertions.assertEquals;
import com.carvetrace.protocol.event.CarveEvent;
import com.carvetrace.sdk.adapter.EventSink;
import com.carvetrace.sdk.adapter.EventSource;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import org.junit.jupiter.api.Test;

class CarveRetentionTest {

    /** In-memory EventSource emitting a fixed list of RawRecords. */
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

    /** In-memory EventSink that collects writes for inspection. */
    static final class InMemorySink implements EventSink {
        final List<CarveEvent> writes = new ArrayList<>();
        boolean flushed;
        @Override public String sinkId() { return "in-memory-sink"; }
        @Override public void write(CarveEvent event) { writes.add(event); }
        @Override public void flush() { flushed = true; }
        @Override public void close() {}
    }

    @Test void older_than_partitions_correctly() {
        long now = System.currentTimeMillis();
        List<EventSource.RawRecord> records = List.of(
                new EventSource.RawRecord("old1".getBytes(), "0", "t", now - 1_000_000_000L),  // ancient
                new EventSource.RawRecord("old2".getBytes(), "1", "t", now - 800_000_000L),
                new EventSource.RawRecord("recent".getBytes(), "2", "t", now - 1000L)
        );
        InMemorySink archive = new InMemorySink();
        CarveRetention r = CarveRetention.builder()
                .source(new InMemorySource(records))
                .archiveSink(archive)
                .policy(RetentionPolicy.olderThan(Duration.ofDays(1)))
                .build();
        CarveRetention.RetentionResult result = r.execute();
        assertEquals(2L, result.archivedEventCount(), "2 old records archived");
        assertEquals(1L, result.retainedEventCount(), "1 recent retained");
        assertEquals(32, result.archiveProofHash().length);
    }

    @Test void keep_last_partitions_correctly() {
        long now = System.currentTimeMillis();
        List<EventSource.RawRecord> records = new ArrayList<>();
        for (int i = 0; i < 100; i++) {
            records.add(new EventSource.RawRecord(("e" + i).getBytes(), String.valueOf(i), "t", now + i));
        }
        InMemorySink archive = new InMemorySink();
        CarveRetention.RetentionResult result = CarveRetention.builder()
                .source(new InMemorySource(records))
                .archiveSink(archive)
                .policy(RetentionPolicy.keepLast(10))
                .build()
                .execute();
        assertEquals(90L, result.archivedEventCount(), "first 90 archived");
        assertEquals(10L, result.retainedEventCount(), "last 10 retained");
    }

    @Test void between_partitions_correctly() {
        long base = 10_000L;
        List<EventSource.RawRecord> records = List.of(
                new EventSource.RawRecord("a".getBytes(), "0", "t", base + 1),
                new EventSource.RawRecord("b".getBytes(), "1", "t", base + 50),
                new EventSource.RawRecord("c".getBytes(), "2", "t", base + 200)
        );
        InMemorySink archive = new InMemorySink();
        CarveRetention.RetentionResult result = CarveRetention.builder()
                .source(new InMemorySource(records))
                .archiveSink(archive)
                .policy(RetentionPolicy.between(base, base + 100))
                .build()
                .execute();
        assertEquals(2L, result.archivedEventCount(), "2 records in [base, base+100] archived");
        assertEquals(1L, result.retainedEventCount());
    }
}
