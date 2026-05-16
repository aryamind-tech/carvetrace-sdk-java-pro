/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.pro.anchor.publisher;

import java.time.Instant;
import java.util.Objects;

/**
 * v0.2.7 (CARVETRACE.ANCHOR.PUBLISHER) — opaque envelope describing one anchor event for external
 * publication. Publishers serialise this to their wire format ; the producer never embeds secrets
 * here.
 *
 * @param seq chain position of the anchor event
 * @param anchoredAt wall-clock instant at which the producer requested the TSA token
 * @param anchoredChainHash 32-byte chain head bound by the anchor
 * @param tsaAuthoritySubject free-form TSA identifier (DigiCert / Sectigo / GlobalSign / etc.)
 * @param tsaTokenDer DER-encoded RFC 3161 TimeStampToken (opaque to publishers)
 * @param producerId logical producer identifier
 */
public record AnchorRecord(
        long seq,
        Instant anchoredAt,
        byte[] anchoredChainHash,
        String tsaAuthoritySubject,
        byte[] tsaTokenDer,
        String producerId) {

    public AnchorRecord {
        Objects.requireNonNull(anchoredAt, "anchoredAt");
        Objects.requireNonNull(anchoredChainHash, "anchoredChainHash");
        Objects.requireNonNull(tsaTokenDer, "tsaTokenDer");
        Objects.requireNonNull(producerId, "producerId");
        if (anchoredChainHash.length != 32) {
            throw new IllegalArgumentException(
                    "anchoredChainHash must be 32 bytes, got " + anchoredChainHash.length);
        }
        if (tsaAuthoritySubject == null) tsaAuthoritySubject = "";
    }
}
