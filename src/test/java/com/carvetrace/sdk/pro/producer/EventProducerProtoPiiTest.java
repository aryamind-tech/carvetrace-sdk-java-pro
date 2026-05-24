/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.pro.producer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.carvetrace.protocol.ai.proto.AiInferenceEvent;
import com.carvetrace.protocol.ai.proto.HumanOversightEvent;
import com.carvetrace.protocol.ai.proto.OversightAction;
import com.carvetrace.protocol.content.ContentRef;
import com.carvetrace.protocol.event.CarveEvent;
import com.carvetrace.protocol.event.EventHash;
import com.carvetrace.protocol.producer.WriteResult;
import com.carvetrace.sdk.chain.ProducerContext;
import com.carvetrace.sdk.pii.EnvPseudonymKeyStore;
import com.carvetrace.sdk.pii.HmacPseudonymizer;
import com.carvetrace.sdk.pii.PiiUnacknowledgedException;
import com.carvetrace.sdk.pii.Pseudonymizer;
import com.google.protobuf.ByteString;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.spec.ECGenParameterSpec;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * B-fail-loud guardrail tests for the typed {@code payload(Message)} entry point on
 * {@link EventProducer}. The producer must :
 *
 * <ol>
 *   <li>Throw {@link PiiUnacknowledgedException} when a PII-bearing proto payload is written
 *       without any posture configured.
 *   <li>Pseudonymize PII fields when a {@link Pseudonymizer} is wired.
 *   <li>Pass through verbatim when {@code .acknowledgePiiSelfManaged()} is called.
 *   <li>Pass through PII-clean payloads regardless of posture.
 * </ol>
 */
class EventProducerProtoPiiTest {

    static final class InMemoryCtx implements ProducerContext {
        final List<CarveEvent> events = new ArrayList<>();
        EventHash head = EventHash.GENESIS;
        long seq = 0;
        long hlc = 0;
        final KeyPair kp;

        InMemoryCtx(KeyPair kp) {
            this.kp = kp;
        }

        @Override
        public String producerId() {
            return "test";
        }

        @Override
        public int shardId() {
            return 0;
        }

        @Override
        public EventHash currentHead() {
            return head;
        }

        @Override
        public byte[] producerKeyFingerprint() {
            return new byte[32];
        }

        @Override
        public KeyPair keyPair() {
            return kp;
        }

        @Override
        public synchronized WriteResult writeEvent(
                byte[] payload, byte[] schemaHash, List<EventHash> intendedAfter) {
            hlc++;
            seq++;
            byte[] hashBytes = new byte[32];
            for (int i = 0; i < 8; i++) {
                hashBytes[i] = (byte) (seq >>> ((7 - i) * 8));
            }
            EventHash h = new EventHash(hashBytes);
            byte[] sh = schemaHash == null ? new byte[32] : schemaHash;
            CarveEvent e =
                    new CarveEvent(
                            h,
                            head,
                            hlc,
                            sh,
                            new byte[32],
                            payload,
                            new byte[64],
                            intendedAfter == null ? List.of() : intendedAfter);
            events.add(e);
            head = h;
            return new WriteResult.Written(e);
        }

        @Override
        public WriteResult writeEvent(
                byte[] payload,
                String eventType,
                byte[] schemaHash,
                List<EventHash> intendedAfter) {
            return writeEvent(payload, schemaHash, intendedAfter);
        }

        @Override
        public WriteResult writeRefEvent(
                ContentRef ref, byte[] schemaHash, List<EventHash> intendedAfter) {
            return writeEvent(ref.toString().getBytes(), schemaHash, intendedAfter);
        }

        @Override
        public Iterator<CarveEvent> events() {
            return events.iterator();
        }

        @Override
        public void close() {}
    }

    private static Pseudonymizer pseudonymizer() {
        byte[] key = "0123456789abcdef0123456789abcdef".getBytes();
        return new HmacPseudonymizer(
                new EnvPseudonymKeyStore(
                        "k",
                        Map.of(
                                "CARVETRACE_PII_KEY_K",
                                Base64.getEncoder().encodeToString(key))));
    }

    private static KeyPair generateKey() throws Exception {
        KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
        g.initialize(new ECGenParameterSpec("secp256r1"));
        return g.generateKeyPair();
    }

    private static AiInferenceEvent.Builder inferenceWith(String subject, String inputRef) {
        return AiInferenceEvent.newBuilder()
                .setModelId("facebook/bart-large-mnli")
                .setModelVersionHash(ByteString.copyFrom(new byte[32]))
                .setInputDataReference(inputRef)
                .setDecision("good fit")
                .setConfidence(0.92)
                .setInferenceHlc(1L)
                .setSubjectPseudonym(subject);
    }

    @Test
    void throws_when_no_posture_set_for_pii_payload() throws Exception {
        InMemoryCtx ctx = new InMemoryCtx(generateKey());
        EventProducer producer = EventProducer.wrap(ctx);

        AiInferenceEvent event = inferenceWith("user-12345", "input_hash=abc;decision_id=ct-1").build();

        assertThatThrownBy(() -> producer.write().payload(event).send())
                .isInstanceOf(PiiUnacknowledgedException.class)
                .hasMessageContaining("AiInferenceEvent")
                .hasMessageContaining("input_data_reference")
                .hasMessageContaining("subject_pseudonym")
                .hasMessageContaining(".pseudonymizer(")
                .hasMessageContaining(".acknowledgePiiSelfManaged()");
        assertThat(ctx.events).as("nothing written when posture missing").isEmpty();
    }

    @Test
    void pseudonymizes_pii_fields_when_pseudonymizer_wired() throws Exception {
        InMemoryCtx ctx = new InMemoryCtx(generateKey());
        EventProducer producer = EventProducer.wrap(ctx).pseudonymizer(pseudonymizer());

        AiInferenceEvent event =
                inferenceWith("user-12345", "input_hash=abc;decision_id=ct-1").build();
        producer.write().payload(event).send();

        assertThat(ctx.events).hasSize(1);
        AiInferenceEvent onChain = AiInferenceEvent.parseFrom(ctx.events.get(0).payload());
        assertThat(onChain.getSubjectPseudonym())
                .as("subject_pseudonym pseudonymized before chain write")
                .isNotEqualTo("user-12345")
                .isNotEmpty();
        assertThat(onChain.getInputDataReference())
                .as("input_data_reference pseudonymized before chain write")
                .isNotEqualTo("input_hash=abc;decision_id=ct-1")
                .isNotEmpty();
        assertThat(onChain.getDecision()).as("non-PII field preserved").isEqualTo("good fit");
        assertThat(onChain.getModelId())
                .as("non-PII field preserved")
                .isEqualTo("facebook/bart-large-mnli");
    }

    @Test
    void passes_through_verbatim_when_self_managed() throws Exception {
        InMemoryCtx ctx = new InMemoryCtx(generateKey());
        EventProducer producer = EventProducer.wrap(ctx).acknowledgePiiSelfManaged();

        AiInferenceEvent event =
                inferenceWith("pseudo-16852973", "input_hash=abc;decision_id=ct-1").build();
        producer.write().payload(event).send();

        assertThat(ctx.events).hasSize(1);
        AiInferenceEvent onChain = AiInferenceEvent.parseFrom(ctx.events.get(0).payload());
        assertThat(onChain.getSubjectPseudonym())
                .as("application-supplied pseudonym preserved verbatim")
                .isEqualTo("pseudo-16852973");
        assertThat(onChain.getInputDataReference())
                .as("application-supplied input ref preserved verbatim")
                .isEqualTo("input_hash=abc;decision_id=ct-1");
    }

    @Test
    void human_oversight_event_also_guarded() throws Exception {
        InMemoryCtx ctx = new InMemoryCtx(generateKey());
        EventProducer producer = EventProducer.wrap(ctx);

        HumanOversightEvent event =
                HumanOversightEvent.newBuilder()
                        .setInferenceEventHash(ByteString.copyFrom(new byte[32]))
                        .setReviewerId("alice@hr.local")
                        .setAction(OversightAction.APPROVE)
                        .setRationale("looks fine")
                        .setReviewedHlc(1L)
                        .setReviewerKeyFingerprint(ByteString.copyFrom(new byte[32]))
                        .setReviewerSignature(ByteString.copyFrom(new byte[64]))
                        .build();

        assertThatThrownBy(() -> producer.write().payload(event).send())
                .isInstanceOf(PiiUnacknowledgedException.class)
                .hasMessageContaining("HumanOversightEvent")
                .hasMessageContaining("reviewer_id");
    }

    @Test
    void raw_bytes_payload_path_does_not_invoke_guardrail() throws Exception {
        // Documents the API surface : the SDK cannot inspect pre-serialised bytes, so the
        // guardrail intentionally does not fire on byte[] payloads. This is the back-compat path.
        InMemoryCtx ctx = new InMemoryCtx(generateKey());
        EventProducer producer = EventProducer.wrap(ctx);

        AiInferenceEvent event = inferenceWith("user-12345", "raw").build();
        producer.write().payload(event.toByteArray()).send();

        assertThat(ctx.events).hasSize(1);
        AiInferenceEvent onChain = AiInferenceEvent.parseFrom(ctx.events.get(0).payload());
        assertThat(onChain.getSubjectPseudonym())
                .as("byte[] path bypasses guardrail by design")
                .isEqualTo("user-12345");
    }
}
