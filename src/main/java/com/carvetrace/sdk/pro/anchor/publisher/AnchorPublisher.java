/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.pro.anchor.publisher;

/**
 * v0.2.7 (CARVETRACE.ANCHOR.PUBLISHER) — publishes an {@link AnchorRecord} to an external
 * destination controlled by the customer (S3 bucket with object lock, syslog server, HEC
 * endpoint, append-only file, etc.). The detection guarantee : a producer-key-compromise
 * scenario 5 attacker cannot retroactively erase external publications without also
 * compromising the customer's destination infrastructure.
 *
 * <p>Implementations MUST :
 *
 * <ul>
 *   <li>Be idempotent on retry — publishing the same record twice has the same effect as once.
 *   <li>Honour the publisher's configured timeout — implementations that block longer than the
 *       timeout cause the scheduler to time out the call and surface a retryable failure.
 *   <li>Throw {@link AnchorPublisherException} (or any {@link RuntimeException}) on failure ;
 *       the orchestrator wraps it and runs the configured retry policy.
 * </ul>
 *
 * <p>Implementations MUST NOT :
 *
 * <ul>
 *   <li>Block the calling thread for more than the timeout — the scheduler invokes publishers
 *       on a dedicated executor and times them out, but well-behaved implementations short-
 *       circuit themselves first.
 *   <li>Mutate or re-sign the {@link AnchorRecord} — the record is the producer's contract.
 *   <li>Pull producer secrets (private key, env vars) into the published payload.
 * </ul>
 */
public interface AnchorPublisher {

    /**
     * Publish the record to the configured external destination. Throws on any failure.
     * Idempotent on retry.
     */
    void publish(AnchorRecord record) throws AnchorPublisherException;

    /**
     * Stable identifier used in metrics ({@code publisher_id} tag) and audit logs. Should be
     * human-readable + unique within the application's publisher set.
     */
    String publisherId();
}
