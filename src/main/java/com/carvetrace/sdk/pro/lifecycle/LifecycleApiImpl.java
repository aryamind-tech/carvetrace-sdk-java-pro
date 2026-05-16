/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 *
 * This file is part of Carvetrace commercial software.
 * Use is governed by the proprietary license at the repository root
 * (see LICENSE file). Commercial license terms apply.
 *
 * Unauthorized copying, distribution, modification, or use of this
 * file, via any medium, is strictly prohibited.
 */
package com.carvetrace.sdk.pro.lifecycle;

import com.google.protobuf.ByteString;
import com.carvetrace.protocol.crypto.KeyFingerprint;
import com.carvetrace.protocol.event.EventHash;
import com.carvetrace.protocol.event.CarveEvent;
import com.carvetrace.protocol.lifecycle.proto.LifecycleEvent;
import com.carvetrace.protocol.lifecycle.proto.ProducerDecommissioned;
import com.carvetrace.protocol.lifecycle.proto.ProducerResumed;
import com.carvetrace.protocol.lifecycle.proto.ProducerSuspended;
import com.carvetrace.protocol.lifecycle.proto.ProducerTransferred;
import com.carvetrace.protocol.producer.WriteResult;
import com.carvetrace.sdk.chain.ProducerContext;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.PublicKey;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Objects;

/**
 * Default {@link LifecycleApi}. Wraps the lifecycle-chain {@link ProducerContext} (the {@code
 * lifecycle/{producerId}} chain) and the data-chain {@link ProducerContext} so it can stamp the
 * data chain's current head into {@code last_event_hash} fields without needing a separate query
 * path.
 *
 * <p>Events are written through the standard {@link ProducerContext#writeEvent(byte[], byte[],
 * java.util.List)} path — no special-case storage, no special-case replication. The lifecycle chain
 * is verifiable by exactly the same {@code ChainVerifier} that walks data chains.
 */
public final class LifecycleApiImpl implements LifecycleApi {

    /** SHA-256 of the LifecycleEvent proto descriptor — bound into every lifecycle event's
     *  canonical preimage so verifiers can confirm the schema the chain was signed against.
     *  Computed once at class load. */
    private static final byte[] LIFECYCLE_SCHEMA_HASH;

    static {
        try {
            LIFECYCLE_SCHEMA_HASH =
                    MessageDigest.getInstance("SHA-256")
                            .digest(LifecycleEvent.getDescriptor().toProto().toByteArray());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 must be available", e);
        }
    }

    private final ProducerContext lifecycleContext;
    private final ProducerContext dataContext;
    private final Clock clock;

    public LifecycleApiImpl(ProducerContext lifecycleContext, ProducerContext dataContext) {
        this(lifecycleContext, dataContext, Clock.systemUTC());
    }

    public LifecycleApiImpl(
            ProducerContext lifecycleContext, ProducerContext dataContext, Clock clock) {
        this.lifecycleContext = Objects.requireNonNull(lifecycleContext, "lifecycleContext");
        this.dataContext = Objects.requireNonNull(dataContext, "dataContext");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Override
    public CarveEvent suspend(String reason, Instant expectedResumeAt) throws IOException {
        Objects.requireNonNull(reason, "reason");
        ProducerSuspended.Builder body =
                ProducerSuspended.newBuilder()
                        .setProducerId(dataContext.producerId())
                        .setReason(reason)
                        .setLastEventHash(headBytes(dataContext));
        if (expectedResumeAt != null) {
            body.setExpectedResumeAt(expectedResumeAt.toEpochMilli());
        }
        LifecycleEvent payload = LifecycleEvent.newBuilder().setSuspended(body.build()).build();
        return write(payload);
    }

    @Override
    public CarveEvent resume() throws IOException {
        ProducerResumed body =
                ProducerResumed.newBuilder()
                        .setProducerId(dataContext.producerId())
                        .setResumedAt(clock.millis())
                        .build();
        LifecycleEvent payload = LifecycleEvent.newBuilder().setResumed(body).build();
        return write(payload);
    }

    @Override
    public CarveEvent decommission(String reason, String successorProducerId) throws IOException {
        Objects.requireNonNull(reason, "reason");
        ProducerDecommissioned.Builder body =
                ProducerDecommissioned.newBuilder()
                        .setProducerId(dataContext.producerId())
                        .setReason(reason)
                        .setLastEventHash(headBytes(dataContext));
        if (successorProducerId != null) {
            body.setSuccessorProducerId(successorProducerId);
        }
        LifecycleEvent payload =
                LifecycleEvent.newBuilder().setDecommissioned(body.build()).build();
        return write(payload);
    }

    @Override
    public CarveEvent transfer(PublicKey newPublicKey, byte[] newKeySignature) throws IOException {
        Objects.requireNonNull(newPublicKey, "newPublicKey");
        Objects.requireNonNull(newKeySignature, "newKeySignature");
        ProducerTransferred body =
                ProducerTransferred.newBuilder()
                        .setProducerId(dataContext.producerId())
                        .setOldProducerKeyFingerprint(
                                ByteString.copyFrom(dataContext.producerKeyFingerprint()))
                        .setNewProducerKey(ByteString.copyFrom(newPublicKey.getEncoded()))
                        .setNewKeySignature(ByteString.copyFrom(newKeySignature))
                        .build();
        LifecycleEvent payload = LifecycleEvent.newBuilder().setTransferred(body).build();
        return write(payload);
    }

    /**
     * Compute the lifecycle producer-id for a given data producer-id. Convenience wrapper around
     * {@link com.carvetrace.protocol.lifecycle.LifecycleProducerId#forProducer}.
     */
    public static String lifecycleProducerIdFor(String dataProducerId) {
        return com.carvetrace.protocol.lifecycle.LifecycleProducerId.forProducer(dataProducerId);
    }

    /** True iff this API has the same producer-id as {@code dataContext}. Test-visible. */
    String dataProducerId() {
        return dataContext.producerId();
    }

    private CarveEvent write(LifecycleEvent payload) throws IOException {
        // v0.1 passed null schemaHash here — implementations that requireNonNull would NPE,
        // and the canonical preimage was undefined. v0.1.1 binds the LifecycleEvent descriptor
        // hash into the preimage so verifiers can confirm the schema the chain was signed against.
        WriteResult result =
                lifecycleContext.writeEvent(
                        payload.toByteArray(), LIFECYCLE_SCHEMA_HASH, List.of());
        if (result instanceof WriteResult.Written written) {
            return written.event();
        }
        throw new IOException(
                "lifecycle write returned unexpected result: " + result.getClass().getSimpleName());
    }

    private static ByteString headBytes(ProducerContext context) {
        EventHash head = context.currentHead();
        return ByteString.copyFrom(head.toByteArray());
    }

    /**
     * No-op holder so static-analysis tools that flag unused imports don't strip {@link
     * KeyFingerprint} — the import documents the canonical fingerprint format used in the
     * transferred event payload.
     */
    @SuppressWarnings("unused")
    private static final Class<?> FINGERPRINT_DOC = KeyFingerprint.class;
}
