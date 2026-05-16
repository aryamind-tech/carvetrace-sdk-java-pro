/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.pro.anchor;

import com.carvetrace.protocol.event.CarveEvent;
import com.carvetrace.protocol.lifecycle.LifecycleSchemaHashes;
import com.carvetrace.protocol.lifecycle.proto.ExternalTimeAnchor;
import com.carvetrace.protocol.lifecycle.proto.LifecycleEvent;
import com.carvetrace.protocol.producer.WriteResult;
import com.carvetrace.sdk.chain.ProducerContext;
import com.carvetrace.verify.tsa.TsaClient;
import com.carvetrace.verify.tsa.TsaException;
import com.google.protobuf.ByteString;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.util.List;
import java.util.Objects;

/**
 * v0.2.5 (CARVETRACE.TSA.ANCHOR.IN.CHAIN) — writes a TSA anchor as a chain event instead of an
 * orphan {@code .tsaa} file on disk.
 *
 * <p>The mechanism : take the current chain head, ask the configured {@link TsaClient} for an
 * RFC 3161 TimeStampToken over its SHA-256, wrap the token in an {@link ExternalTimeAnchor}
 * payload, and append the result as a normal {@link CarveEvent} on the producer's chain. The
 * event's {@code parent_hash} is the chain head, so every prior event becomes cryptographically
 * fixed by the anchor : any tamper of an earlier event breaks the hash cascade through the
 * anchor.
 *
 * <p>This class is the producer-side glue. It lives in {@code carvetrace-sdk-java-pro} so it can
 * depend on both {@code carvetrace-sdk-java-core} ({@link ProducerContext}) and
 * {@code carvetrace-verify} ({@link TsaClient}) without a circular dependency.
 */
public final class TsaAnchorChainEmitter {

    private final TsaClient tsaClient;
    private final Clock clock;

    public TsaAnchorChainEmitter(TsaClient tsaClient) {
        this(tsaClient, Clock.systemUTC());
    }

    public TsaAnchorChainEmitter(TsaClient tsaClient, Clock clock) {
        this.tsaClient = Objects.requireNonNull(tsaClient, "tsaClient");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /**
     * Take {@code ctx.currentHead()}, request a TSA timestamp over its SHA-256, and write the
     * resulting {@link ExternalTimeAnchor}-wrapped event to the chain.
     *
     * @return the newly-written {@link CarveEvent} on success.
     * @throws TsaException if no TSA provider returns a valid token.
     * @throws IOException if the chain write fails.
     */
    public CarveEvent emit(ProducerContext ctx) throws TsaException, IOException {
        Objects.requireNonNull(ctx, "ctx");
        byte[] headBytes = ctx.currentHead().toByteArray();
        if (headBytes.length != 32) {
            throw new IllegalStateException(
                    "ProducerContext.currentHead returned " + headBytes.length + " bytes (expected 32)");
        }
        byte[] toTimestamp;
        try {
            toTimestamp = MessageDigest.getInstance("SHA-256").digest(headBytes);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable on this JRE", e);
        }
        TsaClient.TsaResult result = tsaClient.requestToken(toTimestamp);
        long anchoredAtMillis = clock.millis();
        ExternalTimeAnchor anchor =
                ExternalTimeAnchor.newBuilder()
                        .setAnchoredChainHash(ByteString.copyFrom(headBytes))
                        .setRfc3161Token(ByteString.copyFrom(result.tokenDer()))
                        .setTsaIdentity(result.provider())
                        .setAnchoredHlc(anchoredAtMillis)
                        .build();
        LifecycleEvent payload = LifecycleEvent.newBuilder().setExternalTimeAnchor(anchor).build();
        WriteResult wr =
                ctx.writeEvent(
                        payload.toByteArray(),
                        LifecycleSchemaHashes.EXTERNAL_TIME_ANCHOR,
                        List.of());
        if (wr instanceof WriteResult.Written written) {
            return written.event();
        }
        throw new IOException(
                "anchor-in-chain write returned unexpected result: " + wr.getClass().getSimpleName());
    }
}
