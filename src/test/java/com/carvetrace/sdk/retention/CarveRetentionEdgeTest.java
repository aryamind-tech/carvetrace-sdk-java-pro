/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.retention;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import com.carvetrace.protocol.event.CarveEvent;
import com.carvetrace.sdk.adapter.EventSink;
import com.carvetrace.sdk.adapter.EventSource;
import java.time.Duration;
import java.util.Iterator;
import java.util.List;
import org.junit.jupiter.api.Test;

class CarveRetentionEdgeTest {

    static final class InMemorySource implements EventSource {
        private final List<RawRecord> records;
        InMemorySource(List<RawRecord> records) { this.records = records; }
        @Override public String sourceId() { return "src"; }
        @Override public boolean supportsLive() { return false; }
        @Override public boolean supportsBatch() { return true; }
        @Override public Iterator<RawRecord> poll(Duration timeout) { throw new UnsupportedOperationException(); }
        @Override public Iterator<RawRecord> iterator() { return records.iterator(); }
        @Override public void close() {}
    }

    static final class NoOpSink implements EventSink {
        @Override public String sinkId() { return "noop"; }
        @Override public void write(CarveEvent event) {}
        @Override public void flush() {}
        @Override public void close() {}
    }

    @Test
    void empty_source_returns_zero_archived() {
        CarveRetention.RetentionResult r = CarveRetention.builder()
                .source(new InMemorySource(List.of()))
                .archiveSink(new NoOpSink())
                .policy(RetentionPolicy.olderThan(Duration.ofDays(1)))
                .build()
                .execute();
        assertEquals(0L, r.archivedEventCount());
        assertEquals(0L, r.retainedEventCount());
        assertNotNull(r.archiveProofHash());
        assertEquals(32, r.archiveProofHash().length);
    }

    @Test
    void all_records_retained_when_policy_too_old() {
        long now = System.currentTimeMillis();
        List<EventSource.RawRecord> records = List.of(
                new EventSource.RawRecord("recent".getBytes(), "1", "t", now),
                new EventSource.RawRecord("alsorecent".getBytes(), "2", "t", now));
        CarveRetention.RetentionResult r = CarveRetention.builder()
                .source(new InMemorySource(records))
                .archiveSink(new NoOpSink())
                .policy(RetentionPolicy.olderThan(Duration.ofDays(365 * 100)))  // 100 years
                .build()
                .execute();
        assertEquals(0L, r.archivedEventCount());
        assertEquals(2L, r.retainedEventCount());
    }

    @Test
    void all_records_archived_when_policy_keep_last_zero() {
        List<EventSource.RawRecord> records = List.of(
                new EventSource.RawRecord("a".getBytes(), "1", "t", 1L),
                new EventSource.RawRecord("b".getBytes(), "2", "t", 2L),
                new EventSource.RawRecord("c".getBytes(), "3", "t", 3L));
        CarveRetention.RetentionResult r = CarveRetention.builder()
                .source(new InMemorySource(records))
                .archiveSink(new NoOpSink())
                .policy(RetentionPolicy.keepLast(0))
                .build()
                .execute();
        assertEquals(3L, r.archivedEventCount());
        assertEquals(0L, r.retainedEventCount());
    }

    @Test
    void result_record_accessors() {
        long now = System.currentTimeMillis();
        CarveRetention.RetentionResult r = CarveRetention.builder()
                .source(new InMemorySource(List.of(
                        new EventSource.RawRecord("x".getBytes(), "1", "t", now - 1_000_000_000L))))
                .archiveSink(new NoOpSink())
                .policy(RetentionPolicy.olderThan(Duration.ofMinutes(1)))
                .build()
                .execute();
        assertEquals("noop", r.archiveUri());
        assertNotNull(r.policy());
        assertEquals(RetentionPolicy.Kind.OLDER_THAN, r.policy().kind());
    }
}
