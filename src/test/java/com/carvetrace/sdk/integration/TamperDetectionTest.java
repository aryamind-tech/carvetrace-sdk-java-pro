/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.integration;

import static org.junit.jupiter.api.Assertions.assertFalse;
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
import java.util.List;
import org.junit.jupiter.api.Test;

class TamperDetectionTest {

    private CarveEvent makeSigned(EventHash parent, long hlc, byte[] payload,
                                  KeyPair kp, byte[] fp) throws Exception {
        byte[] preimage = HashComputer.preimage(parent, hlc, new byte[32], fp, payload, List.of());
        EventHash hash = new EventHash(MessageDigest.getInstance("SHA-256").digest(preimage));
        byte[] sig = new EventSigner(kp.getPrivate()).sign(preimage);
        return new CarveEvent(hash, parent, hlc, new byte[32], fp, payload, sig, List.of());
    }

    private CarveEvent[] buildChain(int n, KeyPair kp, byte[] fp) throws Exception {
        CarveEvent[] chain = new CarveEvent[n];
        EventHash parent = EventHash.GENESIS;
        for (int i = 0; i < n; i++) {
            chain[i] = makeSigned(parent, 100L + i, ("e" + i).getBytes(), kp, fp);
            parent = chain[i].hash();
        }
        return chain;
    }

    @Test
    void tampered_payload_detected_via_hash_mismatch() throws Exception {
        KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
        g.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair kp = g.generateKeyPair();
        byte[] fp = KeyFingerprint.fingerprint(kp.getPublic());

        CarveEvent[] chain = buildChain(5, kp, fp);
        // Tamper event #2's payload — but keep its hash + signature unchanged
        // The chain envelope now claims hash X for payload Y; verifier must detect
        CarveEvent original = chain[2];
        CarveEvent tampered = new CarveEvent(
                original.hash(),  // unchanged
                original.parentHash(),  // unchanged
                original.hlc(),
                original.schemaHash(),
                original.producerKeyFingerprint(),
                "TAMPERED-PAYLOAD".getBytes(),  // payload mutated
                original.producerSignature(),  // unchanged signature
                List.of());
        List<CarveEvent> mutated = new ArrayList<>(List.of(chain));
        mutated.set(2, tampered);

        ChainVerificationResult result = ChainVerifier.verify(mutated.iterator(), EventHash.GENESIS);
        assertFalse(result.isVerified(),
                "payload tampering must be detected (hash recomputation mismatch)");
    }

    @Test
    void tampered_intended_after_detected() throws Exception {
        KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
        g.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair kp = g.generateKeyPair();
        byte[] fp = KeyFingerprint.fingerprint(kp.getPublic());

        CarveEvent[] chain = buildChain(3, kp, fp);
        // Add a fake intended_after entry — recomputed preimage will differ from hash
        CarveEvent original = chain[1];
        EventHash fakeRef = new EventHash(new byte[]{
                1,2,3,4,5,6,7,8,9,10,11,12,13,14,15,16,
                17,18,19,20,21,22,23,24,25,26,27,28,29,30,31,32});
        CarveEvent tampered = new CarveEvent(
                original.hash(),
                original.parentHash(),
                original.hlc(),
                original.schemaHash(),
                original.producerKeyFingerprint(),
                original.payload(),
                original.producerSignature(),
                java.util.List.of(fakeRef));  // injected intended_after
        java.util.List<CarveEvent> mutated = new java.util.ArrayList<>(java.util.List.of(chain));
        mutated.set(1, tampered);

        ChainVerificationResult result = ChainVerifier.verify(mutated.iterator(), EventHash.GENESIS);
        assertFalse(result.isVerified(),
                "intended_after tampering must be detected (preimage recomputation mismatch)");
    }
}
