/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.integration;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import com.carvetrace.protocol.chain.HashComputer;
import com.carvetrace.protocol.crypto.KeyFingerprint;
import com.carvetrace.protocol.event.CarveEvent;
import com.carvetrace.protocol.event.EventHash;
import com.carvetrace.sdk.EventSigner;
import com.carvetrace.verify.chain.MultiPartySignatureVerifier;
import com.carvetrace.verify.chain.MultiPartySignatureVerifier.MultiPartyVerificationResult;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.spec.ECGenParameterSpec;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import org.junit.jupiter.api.Test;

class SignatureVerificationE2ETest {

    @Test
    void valid_signature_verifies_with_correct_public_key() throws Exception {
        KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
        g.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair kp = g.generateKeyPair();
        byte[] fp = KeyFingerprint.fingerprint(kp.getPublic());

        // Produce a real signed event
        byte[] preimage = HashComputer.preimage(EventHash.GENESIS, 100L, new byte[32], fp,
                "payload".getBytes(), List.of());
        EventHash hash = new EventHash(MessageDigest.getInstance("SHA-256").digest(preimage));
        byte[] sig = new EventSigner(kp.getPrivate()).sign(preimage);
        CarveEvent event = new CarveEvent(hash, EventHash.GENESIS, 100L, new byte[32], fp,
                "payload".getBytes(), sig, List.of());

        // Wire a fingerprint→key resolver
        Map<String, PublicKey> registry = new HashMap<>();
        registry.put(java.util.HexFormat.of().formatHex(fp), kp.getPublic());
        Function<byte[], PublicKey> resolver = f ->
                registry.get(java.util.HexFormat.of().formatHex(f));

        MultiPartyVerificationResult result = MultiPartySignatureVerifier.verify(event, resolver);
        assertTrue(result.verified(), "valid signature should verify: " + result);
    }

    @Test
    void tampered_signature_fails_verification() throws Exception {
        KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
        g.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair kp = g.generateKeyPair();
        byte[] fp = KeyFingerprint.fingerprint(kp.getPublic());

        byte[] preimage = HashComputer.preimage(EventHash.GENESIS, 100L, new byte[32], fp,
                "payload".getBytes(), List.of());
        EventHash hash = new EventHash(MessageDigest.getInstance("SHA-256").digest(preimage));
        byte[] sig = new EventSigner(kp.getPrivate()).sign(preimage);
        // Flip a bit in the signature
        byte[] tamperedSig = sig.clone();
        tamperedSig[tamperedSig.length / 2] ^= (byte) 0xFF;

        CarveEvent event = new CarveEvent(hash, EventHash.GENESIS, 100L, new byte[32], fp,
                "payload".getBytes(), tamperedSig, List.of());

        Map<String, PublicKey> registry = new HashMap<>();
        registry.put(java.util.HexFormat.of().formatHex(fp), kp.getPublic());
        Function<byte[], PublicKey> resolver = f ->
                registry.get(java.util.HexFormat.of().formatHex(f));

        MultiPartyVerificationResult result = MultiPartySignatureVerifier.verify(event, resolver);
        assertFalse(result.verified(), "tampered signature must fail verification");
    }

    @Test
    void unknown_signer_returns_no_key_failure() throws Exception {
        KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
        g.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair kp = g.generateKeyPair();
        byte[] fp = KeyFingerprint.fingerprint(kp.getPublic());

        byte[] preimage = HashComputer.preimage(EventHash.GENESIS, 100L, new byte[32], fp,
                "payload".getBytes(), List.of());
        EventHash hash = new EventHash(MessageDigest.getInstance("SHA-256").digest(preimage));
        byte[] sig = new EventSigner(kp.getPrivate()).sign(preimage);
        CarveEvent event = new CarveEvent(hash, EventHash.GENESIS, 100L, new byte[32], fp,
                "payload".getBytes(), sig, List.of());

        // Resolver returns null for unknown fingerprint (we don't register the key)
        Function<byte[], PublicKey> resolver = f -> null;

        MultiPartyVerificationResult result = MultiPartySignatureVerifier.verify(event, resolver);
        assertFalse(result.verified(), "missing public key must fail verification");
    }
}
