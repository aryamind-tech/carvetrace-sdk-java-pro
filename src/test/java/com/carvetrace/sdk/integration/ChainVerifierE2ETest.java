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
import com.carvetrace.verify.chain.ChainVerificationResult;
import com.carvetrace.verify.chain.ChainVerifier;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.spec.ECGenParameterSpec;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import org.junit.jupiter.api.Test;

class ChainVerifierE2ETest {

    /** Produce a real signed CarveEvent end-to-end (canonical preimage + ECDSA + SHA-256). */
    private CarveEvent makeSignedEvent(
            EventHash parent, long hlc, byte[] schemaHash, byte[] payload,
            KeyPair kp, byte[] fingerprint) throws Exception {
        byte[] preimage = HashComputer.preimage(parent, hlc, schemaHash, fingerprint, payload, List.of());
        EventHash hash = new EventHash(MessageDigest.getInstance("SHA-256").digest(preimage));
        byte[] sig = new EventSigner(kp.getPrivate()).sign(preimage);
        return new CarveEvent(hash, parent, hlc, schemaHash, fingerprint, payload, sig, List.of());
    }

    @Test
    void chain_verifier_accepts_well_formed_chain() throws Exception {
        KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
        g.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair kp = g.generateKeyPair();
        byte[] fp = KeyFingerprint.fingerprint(kp.getPublic());

        // Build a chain of 5 properly-signed events
        List<CarveEvent> chain = new ArrayList<>();
        EventHash parent = EventHash.GENESIS;
        for (int i = 0; i < 5; i++) {
            CarveEvent e = makeSignedEvent(parent, 100L + i, new byte[32],
                    ("event-" + i).getBytes(), kp, fp);
            chain.add(e);
            parent = e.hash();
        }

        // ChainVerifier should accept this
        ChainVerificationResult result = ChainVerifier.verify(chain.iterator(), EventHash.GENESIS);
        assertTrue(result.isVerified(), "well-formed chain must verify: " + result);
    }

    @Test
    void chain_verifier_rejects_broken_parent_link() throws Exception {
        KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
        g.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair kp = g.generateKeyPair();
        byte[] fp = KeyFingerprint.fingerprint(kp.getPublic());

        // 3 events but the third one points to a wrong parent
        CarveEvent e1 = makeSignedEvent(EventHash.GENESIS, 100L, new byte[32], "e1".getBytes(), kp, fp);
        CarveEvent e2 = makeSignedEvent(e1.hash(), 101L, new byte[32], "e2".getBytes(), kp, fp);
        // Wrong parent — should be e2.hash() but we pass EventHash.GENESIS
        CarveEvent e3broken = makeSignedEvent(EventHash.GENESIS, 102L, new byte[32], "e3".getBytes(), kp, fp);

        ChainVerificationResult result = ChainVerifier.verify(
                List.of(e1, e2, e3broken).iterator(), EventHash.GENESIS);
        assertFalse(result.isVerified(), "broken parent link must fail verification");
    }

    @Test
    void chain_verifier_rejects_wrong_genesis_parent() throws Exception {
        KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
        g.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair kp = g.generateKeyPair();
        byte[] fp = KeyFingerprint.fingerprint(kp.getPublic());

        // First event uses EventHash.GENESIS but verifier expects a non-genesis parent
        CarveEvent e1 = makeSignedEvent(EventHash.GENESIS, 100L, new byte[32], "e1".getBytes(), kp, fp);
        byte[] wrong = new byte[32]; wrong[0] = 0x42;
        ChainVerificationResult result = ChainVerifier.verify(
                List.of(e1).iterator(), new EventHash(wrong));
        assertFalse(result.isVerified(), "wrong expected genesis parent must fail");
    }
}
