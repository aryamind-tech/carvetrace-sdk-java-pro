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
package com.carvetrace.sdk.pro.producer;

import com.carvetrace.protocol.event.EventHash;
import com.carvetrace.protocol.event.CarveEvent;
import com.carvetrace.protocol.pii.PiiFieldRegistry;
import com.carvetrace.protocol.producer.WriteResult;
import com.carvetrace.sdk.pii.PiiPosture;
import com.carvetrace.sdk.pii.PiiUnacknowledgedException;
import com.carvetrace.sdk.pii.Pseudonymizer;
import com.carvetrace.sdk.pii.runtime.ProtoPiiWalker;
import com.carvetrace.sdk.pro.causal.CausalContext;
import com.carvetrace.sdk.pro.lifecycle.LifecycleApi;
import com.carvetrace.sdk.pro.lifecycle.LifecycleApiImpl;
import com.carvetrace.sdk.chain.ProducerContext;
import com.google.protobuf.Message;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * User-facing fluent producer (prompt 03.01). Wraps {@link ProducerContext} so applications never
 * construct events directly; they describe the write through a chained builder and the SDK handles
 * preimage construction, signing, dedup, fsync policy, and CAS commit.
 *
 * <p>The class is named {@code EventProducer} to disambiguate from the {@code @CarveProducer}
 * annotation in {@code com.carvetrace.sdk.annotations}, which marks user methods as event sources at the
 * framework-integration layer (T33). The two have orthogonal roles: the annotation is a
 * declaration, this class is the runtime that performs the write.
 *
 * <h2>Usage</h2>
 *
 * <pre>{@code
 * EventProducer producer = EventProducer.wrap(producerContext);
 *
 * // explicit predecessors
 * CarveEvent e1 = producer.write()
 *         .payload(bytes)
 *         .intendedAfter(prior1, prior2)
 *         .send();
 *
 * // automatic propagation from the consumer that is currently delivering
 * // an event to this thread (or aggregation context)
 * CarveEvent e2 = producer.write()
 *         .payload(bytes)
 *         .send();   // intendedAfter taken from CausalContext.currentCausalHashes()
 * }</pre>
 *
 * <h2>Threading</h2>
 *
 * <p>{@code EventProducer} inherits {@link ProducerContext}'s single-writer contract: at most one
 * thread at a time may invoke {@link WriteRequestBuilder#send()} for a given producer. This matches
 * the canonical hash chain semantic — interleaving two writers would race on the head pointer and
 * produce orphan records.
 */
public final class EventProducer {

    private final ProducerContext context;
    private final ProducerContext lifecycleContext;
    private final PiiPosture piiPosture;
    private final PiiFieldRegistry piiRegistry;

    private EventProducer(
            ProducerContext context,
            ProducerContext lifecycleContext,
            PiiPosture piiPosture,
            PiiFieldRegistry piiRegistry) {
        this.context = context;
        this.lifecycleContext = lifecycleContext;
        this.piiPosture = piiPosture;
        this.piiRegistry = piiRegistry;
    }

    /**
     * Wrap a {@link ProducerContext} so its writes go through the fluent SDK builder. {@link
     * #lifecycle()} will throw on this instance — to enable the lifecycle API, use {@link
     * #wrap(ProducerContext, ProducerContext)} with both the data and the lifecycle chain {@code
     * ProducerContext}s.
     */
    public static EventProducer wrap(ProducerContext context) {
        Objects.requireNonNull(context, "context");
        return new EventProducer(context, null, null, PiiFieldRegistry.loadDefault());
    }

    /**
     * Wrap a producer that has both a data chain and a separate lifecycle chain (T14, prompt
     * 03.04). The {@code lifecycleContext}'s producerId must be the {@link
     * com.carvetrace.protocol.lifecycle.LifecycleProducerId#forProducer lifecycle/} sibling of the data
     * context's producerId — enforced at construction so a lifecycle event never lands on a data
     * chain by mistake.
     */
    public static EventProducer wrap(ProducerContext context, ProducerContext lifecycleContext) {
        Objects.requireNonNull(context, "context");
        Objects.requireNonNull(lifecycleContext, "lifecycleContext");
        String expected =
                com.carvetrace.protocol.lifecycle.LifecycleProducerId.forProducer(context.producerId());
        if (!expected.equals(lifecycleContext.producerId())) {
            throw new IllegalArgumentException(
                    "lifecycleContext producerId must be '"
                            + expected
                            + "' but is '"
                            + lifecycleContext.producerId()
                            + "'");
        }
        return new EventProducer(context, lifecycleContext, null, PiiFieldRegistry.loadDefault());
    }

    /**
     * Returns a producer copy that auto-applies the given {@link Pseudonymizer} to PII-marked
     * fields of any typed payload (see {@code .write().payload(Message)}) whose proto descriptor
     * is listed in {@link PiiFieldRegistry}. The original PII never reaches the chain — only the
     * pseudonyms do. Mutually exclusive with {@link #acknowledgePiiSelfManaged()}.
     */
    public EventProducer pseudonymizer(Pseudonymizer pseudonymizer) {
        Objects.requireNonNull(pseudonymizer, "pseudonymizer");
        return new EventProducer(
                context, lifecycleContext, new PiiPosture.Pseudonymizing(pseudonymizer), piiRegistry);
    }

    /**
     * Returns a producer copy that declares the application pseudonymizes upstream of the SDK ;
     * typed PII-bearing payloads are written verbatim. Mutually exclusive with {@link
     * #pseudonymizer(Pseudonymizer)}. Use when caller-side opacity is already guaranteed (e.g. the
     * caller hashed the natural identifier before constructing the proto).
     */
    public EventProducer acknowledgePiiSelfManaged() {
        return new EventProducer(context, lifecycleContext, PiiPosture.SelfManaged.INSTANCE, piiRegistry);
    }

    /**
     * Apply the producer's PII posture to {@code protoPayload} and return the resulting
     * serialised bytes WITHOUT writing anything to the chain. Useful for outbox / write-later
     * patterns where the chain commit happens asynchronously but the PII posture check must
     * fire synchronously so clear-text PII cannot leak into an intermediate outbox row.
     *
     * <p>Behaviour mirrors {@link WriteRequestBuilder#payload(Message)} : throws
     * {@link PiiUnacknowledgedException} on missing posture, pseudonymizes when a
     * {@link Pseudonymizer} is wired, passes through verbatim under {@link PiiPosture.SelfManaged}.
     */
    public byte[] prepareProtoBytes(Message protoPayload) {
        Objects.requireNonNull(protoPayload, "protoPayload");
        String fullName = protoPayload.getDescriptorForType().getFullName();
        Set<String> piiFields = piiRegistry.piiFieldsOf(fullName);
        Message effective = protoPayload;
        if (!piiFields.isEmpty()) {
            if (piiPosture == null) {
                throw new PiiUnacknowledgedException(fullName, piiFields);
            }
            if (piiPosture instanceof PiiPosture.Pseudonymizing wp) {
                effective = ProtoPiiWalker.apply(protoPayload, wp.pseudonymizer(), piiFields);
            }
            // SelfManaged : pass through verbatim.
        }
        return effective.toByteArray();
    }

    /** The wrapped {@link ProducerContext} — exposed for callers that need lower-level access. */
    public ProducerContext context() {
        return context;
    }

    /**
     * The lifecycle API for this producer, or throws if no lifecycle chain was wired at
     * construction time. Lifecycle events are written to a separate {@code lifecycle/X} chain (T14
     * §23.1) so consumers can subscribe to lifecycle transitions without scanning every data event.
     */
    public LifecycleApi lifecycle() {
        if (lifecycleContext == null) {
            throw new IllegalStateException(
                    "no lifecycle chain wired — use EventProducer.wrap(data, lifecycle) to enable"
                            + " the lifecycle API");
        }
        return new LifecycleApiImpl(lifecycleContext, context);
    }

    /** Begin a new write. Configure the builder, then call {@link WriteRequestBuilder#send()}. */
    public WriteRequestBuilder write() {
        return new WriteRequestBuilder(this);
    }

    /**
     * Begin a new compound write (T22, prompt 03.05). The returned builder accumulates sub-events;
     * {@code .send()} encodes them as one CompoundPayload and commits a single chain entry — atomic
     * via the standard CAS path. Consumers see one {@link com.carvetrace.protocol.event.CarveEvent} whose
     * payload decodes back to a {@link com.carvetrace.sdk.compound.CompoundEvent}.
     */
    public com.carvetrace.sdk.pro.compound.CompoundWriteBuilder writeCompound() {
        return new com.carvetrace.sdk.pro.compound.CompoundWriteBuilder(this);
    }

    /**
     * Fluent builder. Mutations return {@code this} so calls chain. The builder itself is not
     * thread-safe — construct one per write. {@link #send()} commits the event.
     */
    public static final class WriteRequestBuilder {

        /** Default zero-bytes schema hash used when the application does not declare a schema. */
        private static final byte[] EMPTY_SCHEMA_HASH = new byte[32];

        private final EventProducer producer;
        private byte[] payload;
        private com.carvetrace.protocol.content.ContentRef contentRef;
        private byte[] idempotencyToken;
        private byte[] schemaHash;
        private List<EventHash> intendedAfter;
        private boolean intendedAfterExplicit;
        private String eventType = "";

        private WriteRequestBuilder(EventProducer producer) {
            this.producer = producer;
        }

        /**
         * Bind this event to a 32-byte schema descriptor hash. The value IS part of the canonical
         * preimage and therefore changes the event's hash + signature. Defaults to all-zero bytes
         * (i.e., "no schema declared") when omitted.
         *
         * <p>This is distinct from {@link #idempotencyToken(byte[])}, which is a dedup key and is
         * NEVER part of the preimage. v0.1.0 conflated the two ; v0.1.1 separated them.
         */
        public WriteRequestBuilder schemaHash(byte[] schemaHash) {
            Objects.requireNonNull(schemaHash, "schemaHash");
            if (schemaHash.length != 32) {
                throw new IllegalArgumentException(
                        "schemaHash must be 32 bytes, got " + schemaHash.length);
            }
            this.schemaHash = schemaHash.clone();
            return this;
        }

        /**
         * Tag this write with an out-of-envelope domain identifier (e.g. {@code
         * "payment.processed"}) that the F-STORE-QUERY-1 query index uses to support {@code
         * QueryByEventType}. Empty string (the default) preserves byte-identical behaviour with
         * the no-eventType code path.
         *
         * <p>Recommended convention: lowercase dotted-segment identifiers, e.g. {@code
         * "domain.action"}; the SDK does not enforce a format because the index treats the
         * string as opaque UTF-8 bytes.
         */
        public WriteRequestBuilder eventType(String eventType) {
            this.eventType = Objects.requireNonNull(eventType, "eventType");
            return this;
        }

        /**
         * The event payload — required for inline events. Mutually exclusive with {@link
         * #contentRef}.
         *
         * <p>This overload takes pre-serialised bytes. The SDK cannot inspect the type of the
         * payload from raw bytes and therefore does NOT apply the {@link PiiPosture} guardrail
         * here. Prefer {@link #payload(Message)} for proto payloads so the registry check fires.
         */
        public WriteRequestBuilder payload(byte[] payload) {
            this.payload = Objects.requireNonNull(payload, "payload");
            return this;
        }

        /**
         * Typed proto payload — applies the producer's {@link PiiPosture} guardrail before
         * serialization :
         *
         * <ul>
         *   <li>If the proto descriptor full-name appears in {@link PiiFieldRegistry} AND no
         *       posture is set, throws {@link PiiUnacknowledgedException}.
         *   <li>If posture is {@link PiiPosture.Pseudonymizing}, the SDK walks the registered
         *       fields and replaces each with the pseudonym before {@code toByteArray()}.
         *   <li>If posture is {@link PiiPosture.SelfManaged}, the message is serialised verbatim
         *       (the application takes responsibility for upstream pseudonymization).
         *   <li>If the message has no registered PII fields, the message is serialised verbatim
         *       regardless of posture (no-op fast path).
         * </ul>
         *
         * <p>B-fail-loud guardrail rationale : the chain is immutable. Clear-text PII written
         * here cannot be deleted. The SDK refuses to be the silent path.
         */
        public WriteRequestBuilder payload(Message protoPayload) {
            Objects.requireNonNull(protoPayload, "protoPayload");
            String fullName = protoPayload.getDescriptorForType().getFullName();
            Set<String> piiFields = producer.piiRegistry.piiFieldsOf(fullName);
            Message effective = protoPayload;
            if (!piiFields.isEmpty()) {
                if (producer.piiPosture == null) {
                    throw new PiiUnacknowledgedException(fullName, piiFields);
                }
                if (producer.piiPosture instanceof PiiPosture.Pseudonymizing wp) {
                    effective = ProtoPiiWalker.apply(protoPayload, wp.pseudonymizer(), piiFields);
                }
                // SelfManaged : pass through verbatim. The caller has accepted responsibility.
            }
            this.payload = effective.toByteArray();
            return this;
        }

        /**
         * Apply {@link com.carvetrace.sdk.pii.runtime.PiiAwareWrite} to the given object — walking
         * its {@link com.carvetrace.sdk.pii.PII}-annotated fields and replacing each one with the
         * configured {@link com.carvetrace.sdk.pii.Pseudonymizer}'s output — then serialise the
         * object's {@code toString()} bytes as the payload. RGPD Article 32 / EU AI Act Article
         * 12.2(c) integration : the chain stores ONLY pseudonyms ; the original PII never reaches
         * the chain. Use this overload when the application's payload is a domain object with
         * {@code @PII}-annotated fields, instead of pre-serialised bytes.
         */
        public <T> WriteRequestBuilder piiPayload(
                T payloadObject,
                com.carvetrace.sdk.pii.runtime.PiiAwareWrite piiAware) {
            Objects.requireNonNull(payloadObject, "payloadObject");
            Objects.requireNonNull(piiAware, "piiAware");
            piiAware.applyTo(payloadObject);
            this.payload = payloadObject.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
            return this;
        }

        /**
         * Attach a by-reference content descriptor to this write (PM.01, spec v2.4). The event's
         * payload becomes the canonical encoding of the {@link com.carvetrace.protocol.content.ContentRef}
         * and its {@code schema_hash} is set to {@link
         * com.carvetrace.protocol.content.ContentRefSchema#SCHEMA_HASH}. Mutually exclusive with {@link
         * #payload}.
         *
         * <p>The SDK does NOT fetch the referenced content — customer storage is authoritative.
         * Applications hash their content with {@link com.carvetrace.protocol.content.CarveContent#hash}
         * (or any SHA-256 streaming primitive) and pass the digest plus URI plus size plus type.
         */
        public WriteRequestBuilder contentRef(com.carvetrace.protocol.content.ContentRef ref) {
            this.contentRef = Objects.requireNonNull(ref, "ref");
            return this;
        }

        /** Convenience that builds the {@link com.carvetrace.protocol.content.ContentRef} inline. */
        public WriteRequestBuilder contentRef(
                String uri, byte[] contentHash, long contentSize, String contentType) {
            return contentRef(
                    new com.carvetrace.protocol.content.ContentRef(
                            uri, contentHash, contentSize, contentType));
        }

        /** Optional dedup token. Pass {@code null} to skip the dedup index entirely. */
        public WriteRequestBuilder idempotencyToken(byte[] token) {
            this.idempotencyToken = token;
            return this;
        }

        /**
         * Explicit causal predecessors. Calling this — even with an empty list — disables the
         * automatic {@link CausalContext} fallback for this write. Pass varargs or a list.
         */
        public WriteRequestBuilder intendedAfter(EventHash... hashes) {
            Objects.requireNonNull(hashes, "hashes");
            return intendedAfter(List.of(hashes));
        }

        /** {@inheritDoc} */
        public WriteRequestBuilder intendedAfter(List<EventHash> hashes) {
            Objects.requireNonNull(hashes, "hashes");
            this.intendedAfter = List.copyOf(hashes);
            this.intendedAfterExplicit = true;
            return this;
        }

        /**
         * Commit the write. Returns the resulting {@link CarveEvent} on a fresh write, or — if a
         * dedup token was supplied and matched a prior event — looks up the prior event from the
         * chain and returns it.
         *
         * <p>If {@link #intendedAfter(EventHash...)} (or its list form) was not called, the builder
         * folds in {@link CausalContext#currentCausalHashes()} from the calling scope — the killer
         * feature that frees user code from having to plumb hashes through. An explicitly-empty
         * {@code intendedAfter} call disables the fallback and writes with no declared
         * predecessors.
         */
        public CarveEvent send() throws IOException {
            if (payload == null && contentRef == null) {
                throw new NullPointerException(
                        "either .payload(...) or .contentRef(...) must be set before .send()");
            }
            if (payload != null && contentRef != null) {
                throw new IllegalStateException(
                        "payload and contentRef are mutually exclusive — pick one mode");
            }
            List<EventHash> resolved =
                    intendedAfterExplicit ? intendedAfter : CausalContext.currentCausalHashes();
            byte[] effectiveSchemaHash = schemaHash != null ? schemaHash : EMPTY_SCHEMA_HASH;
            WriteResult result;
            if (contentRef != null) {
                // writeRefEvent retains the v0.1 signature ; the schemaHash is forced to
                // ContentRefSchema.SCHEMA_HASH inside the impl. The idempotencyToken position is
                // preserved here for back-compat ; a future refactor should move it to a
                // separate slot too. See Issue 12.4 follow-up tracking.
                result = producer.context.writeRefEvent(contentRef, idempotencyToken, resolved);
            } else {
                // 5-arg writeEvent : schemaHash and idempotencyToken are SEPARATE concerns.
                // schemaHash is part of the canonical preimage ; idempotencyToken is NOT.
                // This was the v0.1 bug (Issue 12.4) — the dedup token was passed where the
                // schema hash should go, silently changing every event's canonical hash.
                result =
                        producer.context.writeEvent(
                                payload,
                                eventType,
                                effectiveSchemaHash,
                                resolved,
                                idempotencyToken);
            }
            if (result instanceof WriteResult.Written written) {
                return written.event();
            }
            if (result instanceof WriteResult.Deduplicated dedup) {
                // Dedup hit — the prior event with this token was already committed. Walk the
                // chain to surface the canonical event. The walk is bounded by the chain's
                // length; for typical idempotency-keyed workloads this is a few-step lookup.
                return resolveDeduplicatedEvent(producer.context, dedup.eventHash());
            }
            throw new IllegalStateException("unknown WriteResult variant: " + result);
        }

        private static CarveEvent resolveDeduplicatedEvent(ProducerContext context, EventHash hash) {
            for (var it = context.events(); it.hasNext(); ) {
                CarveEvent e = it.next();
                if (e.hash().equals(hash)) {
                    return e;
                }
            }
            // The dedup index pointed at a hash that the chain walk could not find. This is an
            // I3 violation (dedup table out of sync with the chain) — fail loudly so the
            // operator notices instead of silently returning null.
            throw new UncheckedIOException(
                    new IOException(
                            "dedup index referenced "
                                    + hash
                                    + " but the chain does not contain that event — invariant"
                                    + " I3 (no duplicate ack per idempotency token) is broken"));
        }

        /** Test-visible accessor — useful to assert the resolved list before {@code send}. */
        List<EventHash> resolvedIntendedAfter() {
            return intendedAfterExplicit
                    ? List.copyOf(intendedAfter)
                    : List.copyOf(new ArrayList<>(CausalContext.currentCausalHashes()));
        }
    }
}
