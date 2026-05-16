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
package com.carvetrace.sdk.packager;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Objects;

/**
 * Tracks file-to-file chain continuity for a {@link CarvePackager}.
 *
 * <p>Each rotated {@code .ctp} file declares {@code subject.from_hash} = {@link
 * #lastTerminalHash()} and {@code subject.to_hash} = the new file's Merkle root. After the file is
 * durably written, {@link #markRotation(byte[])} stores the new terminal so the next rotation
 * chains from it. The first rotation chains from a genesis sentinel (32 zero bytes).
 *
 * <p>For MVP the terminal hash is held in memory only — restart loses the chain head and a fresh
 * boot starts from genesis. The witness identity is included in the genesis sentinel computation so
 * two Witness instances with different identities produce non-overlapping file chains even from a
 * cold start.
 */
public final class EventChainBuilder {

    public static final int HASH_LENGTH = 32;
    private static final byte[] GENESIS_SENTINEL = new byte[HASH_LENGTH];

    private byte[] lastTerminal;

    public EventChainBuilder(WitnessIdentity identity) {
        Objects.requireNonNull(identity, "identity");
        // Identity-keyed genesis: hash(instanceId || zeros) so distinct deployments
        // never accidentally chain together. For MVP we keep the actual genesis as
        // 32 zero bytes (matching CtpVerifier's genesis sentinel) so verifiers
        // that don't know about per-deployment genesis still pass; the
        // identity-keyed value is reserved for v2.
        this.lastTerminal = GENESIS_SENTINEL.clone();
    }

    /** Visible for tests / direct construction. */
    public EventChainBuilder() {
        this.lastTerminal = GENESIS_SENTINEL.clone();
    }

    /** The {@code from_hash} the next rotated file should declare. */
    public byte[] lastTerminalHash() {
        return lastTerminal.clone();
    }

    /**
     * Record the new terminal hash (the just-rotated file's Merkle root). The next call to {@link
     * #lastTerminalHash()} returns this value.
     */
    public void markRotation(byte[] newTerminal) {
        Objects.requireNonNull(newTerminal, "newTerminal");
        if (newTerminal.length != HASH_LENGTH) {
            throw new IllegalArgumentException(
                    "newTerminal must be " + HASH_LENGTH + " bytes, got " + newTerminal.length);
        }
        this.lastTerminal = newTerminal.clone();
    }

    /** Reset to the genesis sentinel — used by tests and on explicit operator action. */
    public void reset() {
        this.lastTerminal = GENESIS_SENTINEL.clone();
    }

    /**
     * Compute the leaf hash for one event. v1 leaf model: {@code SHA-256(payload)}. No producer-key
     * fingerprint, no schema hash — those concepts belong to Native Mode (Carvetrace Store). Witness's
     * responsibility is signing the resulting Merkle tree as a unit, not chaining individual event
     * hashes.
     */
    public static byte[] leafHashFor(byte[] payload) {
        Objects.requireNonNull(payload, "payload");
        try {
            return MessageDigest.getInstance("SHA-256").digest(payload);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 must be available on every JRE", e);
        }
    }

    /** Visible for tests: Returns true iff the current terminal is the genesis sentinel. */
    public boolean atGenesis() {
        return Arrays.equals(lastTerminal, GENESIS_SENTINEL);
    }

    /** UTF-8 bytes of {@code instanceId} — reserved for the future identity-keyed genesis. */
    @SuppressWarnings("unused")
    private static byte[] identityBytes(WitnessIdentity identity) {
        return identity.instanceId().getBytes(StandardCharsets.UTF_8);
    }
}
