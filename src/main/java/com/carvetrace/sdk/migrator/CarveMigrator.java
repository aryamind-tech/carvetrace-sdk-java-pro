/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.migrator;

import com.carvetrace.protocol.event.EventHash;
import com.carvetrace.sdk.adapter.EventSource;
import com.carvetrace.sdk.pro.producer.EventProducer;
import java.util.Iterator;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * One-shot batch migrator (REPACKAGING.FULL Step 8). Enumerates an {@link EventSource} once
 * (batch mode), signs + chains each {@link EventSource.RawRecord} through the {@link EventProducer},
 * and exits when the source is exhausted.
 *
 * <p>Use case : onboarding existing systems to evidence-grade logging — historical CSV / JDBC
 * SELECT data is migrated to an immutable chain ; the live system then switches to
 * {@link com.carvetrace.sdk.bridge.CarveBridge} mode for ongoing events.
 *
 * <h2>YAML schema mapping (Decision 2 default)</h2>
 * <p>For sources that don't natively know the carvetrace event schema, the operator supplies
 * a YAML schema-mapping file that tells the migrator which source field becomes
 * {@code payload}, which becomes {@code eventType}, and which becomes
 * {@code intended_after} (best-effort cross-producer Position 1). The migrator passes those
 * choices through to the producer.
 */
public final class CarveMigrator {

    private static final Logger LOG = LoggerFactory.getLogger(CarveMigrator.class);

    private final EventSource source;
    private final EventProducer producer;
    private final AtomicLong migrated = new AtomicLong();
    private EventHash lastHash;

    public CarveMigrator(EventSource source, EventProducer producer) {
        this.source = Objects.requireNonNull(source, "source");
        this.producer = Objects.requireNonNull(producer, "producer");
        if (!source.supportsBatch()) {
            throw new IllegalArgumentException(source.sourceId() + " does not support batch mode");
        }
    }

    /** Drain the source. Returns the last produced event's chain hash. */
    public MigrationResult run() {
        LOG.info("migrator starting from {}", source.sourceId());
        Iterator<EventSource.RawRecord> it = source.iterator();
        while (it.hasNext()) {
            EventSource.RawRecord r = it.next();
            try {
                lastHash = producer.write()
                        .payload(r.payload())
                        .eventType(r.eventType())
                        .send()
                        .hash();
                long n = migrated.incrementAndGet();
                if (n % 10_000 == 0) {
                    LOG.info("migrated {} records", n);
                }
            } catch (Exception e) {
                LOG.error("migrator failed at record {} offset={}", migrated.get(), r.sourceOffset(), e);
                throw new RuntimeException("migration aborted", e);
            }
        }
        LOG.info("migrator finished : {} records, head={}", migrated.get(), lastHash);
        return new MigrationResult(migrated.get(), lastHash);
    }

    public long migratedCount() { return migrated.get(); }

    public record MigrationResult(long recordCount, EventHash chainHead) {}
}
