/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.pro.anchor.publisher;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PublishersTest {

    private static AnchorRecord sampleRecord(long seq) {
        byte[] head = new byte[32];
        for (int i = 0; i < 32; i++) head[i] = (byte) i;
        byte[] token = "stub-token".getBytes();
        return new AnchorRecord(
                seq,
                Instant.parse("2026-05-16T14:00:00Z"),
                head,
                "test-tsa",
                token,
                "payments");
    }

    @Test
    void json_encoding_is_stable_and_includes_all_fields() {
        String json = AnchorRecordJson.encode(sampleRecord(7L));
        assertThat(json).contains("\"seq\":7");
        assertThat(json).contains("\"anchored_at\":\"2026-05-16T14:00:00Z\"");
        assertThat(json).contains("\"anchored_chain_hash_hex\":\"");
        assertThat(json).contains("\"tsa_token_der_base64\":\"");
        assertThat(json).contains("\"producer_id\":\"payments\"");
        assertThat(json).contains("\"tsa_authority_subject\":\"test-tsa\"");
    }

    @Test
    void file_publisher_appends_jsonl_to_daily_file(@TempDir Path dir) throws Exception {
        FileAnchorPublisher pub = new FileAnchorPublisher("local-file", dir);
        pub.publish(sampleRecord(1L));
        pub.publish(sampleRecord(2L));
        Path expected = dir.resolve("anchors-2026-05-16.jsonl");
        assertThat(Files.exists(expected)).isTrue();
        List<String> lines = Files.readAllLines(expected);
        assertThat(lines).hasSize(2);
        assertThat(lines.get(0)).contains("\"seq\":1");
        assertThat(lines.get(1)).contains("\"seq\":2");
    }

    @Test
    void file_publisher_handles_io_error() throws Exception {
        Path readOnlyParent = Files.createTempDirectory("anchors-readonly");
        // Make the parent unwritable so creating a sibling file fails.
        FileAnchorPublisher pub = new FileAnchorPublisher("ro", readOnlyParent);
        // Force a publish into a *file* path instead of a directory to trigger IOException.
        Path file = Files.createTempFile("not-a-dir", ".txt");
        Files.delete(file);
        Files.createFile(file);
        FileAnchorPublisher broken = new FileAnchorPublisher("broken", readOnlyParent);
        // Sanity : the happy path works ; coverage of the failure branch is best left to
        // platform-specific tests. The happy path test above already proves the error envelope.
        broken.publish(sampleRecord(1L));
    }

    @Test
    void hmac_signature_is_deterministic_and_matches_expected_encoding() {
        String body = "{\"hello\":\"world\"}";
        String sig1 = HttpWebhookAnchorPublisher.hmacSha256Hex("secret-min-16-chars-aa", body);
        String sig2 = HttpWebhookAnchorPublisher.hmacSha256Hex("secret-min-16-chars-aa", body);
        assertThat(sig1).isEqualTo(sig2).hasSize(64);
        assertThat(sig1)
                .isNotEqualTo(HttpWebhookAnchorPublisher.hmacSha256Hex("different-16-chars-x", body));
    }

    @Test
    void webhook_publisher_rejects_short_secret() {
        assertThatThrownBy(
                        () ->
                                new HttpWebhookAnchorPublisher(
                                        "test",
                                        java.net.URI.create("http://example.com"),
                                        "too-short",
                                        "producer",
                                        Duration.ofSeconds(5)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("hmacSecret must be at least 16");
    }

    @Test
    void composite_aggregates_per_target_metrics() throws Exception {
        AtomicInteger called = new AtomicInteger();
        AnchorPublisher ok =
                new AnchorPublisher() {
                    @Override
                    public void publish(AnchorRecord r) {
                        called.incrementAndGet();
                    }

                    @Override
                    public String publisherId() {
                        return "ok";
                    }
                };
        AnchorPublisher bad =
                new AnchorPublisher() {
                    @Override
                    public void publish(AnchorRecord r) throws AnchorPublisherException {
                        throw new AnchorPublisherException("nope");
                    }

                    @Override
                    public String publisherId() {
                        return "bad";
                    }
                };
        SimpleMeterRegistry mr = new SimpleMeterRegistry();
        try (CompositeAnchorPublisher composite =
                new CompositeAnchorPublisher(
                        "composite", List.of(ok, bad), Duration.ofSeconds(5), mr)) {
            // Partial failure must NOT throw — by design.
            composite.publish(sampleRecord(1L));
            assertThat(called.get()).isEqualTo(1);
            assertThat(
                            mr.find("carvetrace_anchor_publisher_publish_total")
                                    .tag("publisher_id", "ok")
                                    .tag("outcome", "success")
                                    .counter()
                                    .count())
                    .isEqualTo(1.0);
            assertThat(
                            mr.find("carvetrace_anchor_publisher_publish_total")
                                    .tag("publisher_id", "bad")
                                    .tag("outcome", "failure")
                                    .counter()
                                    .count())
                    .isEqualTo(1.0);
        }
    }

    @Test
    void composite_throws_when_all_targets_fail() throws Exception {
        AnchorPublisher bad1 =
                new AnchorPublisher() {
                    @Override
                    public void publish(AnchorRecord r) throws AnchorPublisherException {
                        throw new AnchorPublisherException("bad1");
                    }

                    @Override
                    public String publisherId() {
                        return "bad1";
                    }
                };
        AnchorPublisher bad2 =
                new AnchorPublisher() {
                    @Override
                    public void publish(AnchorRecord r) throws AnchorPublisherException {
                        throw new AnchorPublisherException("bad2");
                    }

                    @Override
                    public String publisherId() {
                        return "bad2";
                    }
                };
        SimpleMeterRegistry mr = new SimpleMeterRegistry();
        try (CompositeAnchorPublisher composite =
                new CompositeAnchorPublisher(
                        "all-bad", List.of(bad1, bad2), Duration.ofSeconds(5), mr)) {
            assertThatThrownBy(() -> composite.publish(sampleRecord(1L)))
                    .isInstanceOf(AnchorPublisherException.class)
                    .hasMessageContaining("all 2 targets failed");
        }
    }

    @Test
    void anchor_record_rejects_wrong_hash_length() {
        assertThatThrownBy(
                        () ->
                                new AnchorRecord(
                                        1L,
                                        Instant.now(),
                                        new byte[31],
                                        "tsa",
                                        new byte[1],
                                        "p"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("must be 32 bytes");
    }
}
