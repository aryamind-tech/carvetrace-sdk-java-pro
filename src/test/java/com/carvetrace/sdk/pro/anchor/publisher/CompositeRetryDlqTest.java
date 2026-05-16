/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.pro.anchor.publisher;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class CompositeRetryDlqTest {

    private static AnchorRecord record(long seq) {
        byte[] head = new byte[32];
        return new AnchorRecord(
                seq, Instant.parse("2026-05-16T14:00:00Z"), head, "tsa", new byte[1], "p");
    }

    @Test
    void no_retry_policy_drops_immediately_and_increments_dead_letter_counter() throws Exception {
        AnchorPublisher bad =
                new AnchorPublisher() {
                    @Override
                    public void publish(AnchorRecord r) throws AnchorPublisherException {
                        throw new AnchorPublisherException("permanent");
                    }

                    @Override
                    public String publisherId() {
                        return "bad";
                    }
                };
        SimpleMeterRegistry mr = new SimpleMeterRegistry();
        try (CompositeAnchorPublisher composite =
                new CompositeAnchorPublisher(
                        "no-retry",
                        List.of(bad),
                        Duration.ofSeconds(5),
                        mr,
                        Executors.newSingleThreadExecutor(),
                        true,
                        RetryPolicy.noRetry())) {
            try {
                composite.publish(record(1));
            } catch (AnchorPublisherException ignored) {
            }
            assertThat(composite.dlqSize("bad")).isEqualTo(0L);
            assertThat(
                            mr.find("carvetrace_anchor_publisher_dead_letter_total")
                                    .tag("publisher_id", "bad")
                                    .counter()
                                    .count())
                    .isEqualTo(1.0);
        }
    }

    @Test
    void failure_enqueues_to_dlq_and_dlq_size_metric_reflects_it() throws Exception {
        AnchorPublisher bad =
                new AnchorPublisher() {
                    @Override
                    public void publish(AnchorRecord r) throws AnchorPublisherException {
                        throw new AnchorPublisherException("transient");
                    }

                    @Override
                    public String publisherId() {
                        return "transient-target";
                    }
                };
        SimpleMeterRegistry mr = new SimpleMeterRegistry();
        try (CompositeAnchorPublisher composite =
                new CompositeAnchorPublisher(
                        "with-retry",
                        List.of(bad),
                        Duration.ofSeconds(5),
                        mr,
                        Executors.newSingleThreadExecutor(),
                        true,
                        new RetryPolicy(3, Duration.ofSeconds(60), 1000))) {
            try {
                composite.publish(record(1));
            } catch (AnchorPublisherException ignored) {
            }
            assertThat(composite.dlqSize("transient-target")).isEqualTo(1L);
            double gauge =
                    mr.find("carvetrace_anchor_publisher_dead_letter_size")
                            .tag("publisher_id", "transient-target")
                            .gauge()
                            .value();
            assertThat(gauge).isEqualTo(1.0);
            // Dead-letter counter is for FINAL drops, not enqueues — should still be 0.
            assertThat(
                            mr.find("carvetrace_anchor_publisher_dead_letter_total")
                                    .tag("publisher_id", "transient-target")
                                    .counter()
                                    .count())
                    .isEqualTo(0.0);
        }
    }

    @Test
    void retry_succeeds_on_subsequent_publish_call_and_drains_dlq() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        AnchorPublisher flaky =
                new AnchorPublisher() {
                    @Override
                    public void publish(AnchorRecord r) throws AnchorPublisherException {
                        int n = calls.incrementAndGet();
                        if (n == 1) throw new AnchorPublisherException("transient first call");
                    }

                    @Override
                    public String publisherId() {
                        return "flaky";
                    }
                };
        SimpleMeterRegistry mr = new SimpleMeterRegistry();
        // 0 ms backoff so the retry is immediately due on the next publish() call.
        try (CompositeAnchorPublisher composite =
                new CompositeAnchorPublisher(
                        "drain-test",
                        List.of(flaky),
                        Duration.ofSeconds(5),
                        mr,
                        Executors.newSingleThreadExecutor(),
                        true,
                        new RetryPolicy(3, Duration.ofMillis(1), 1000))) {
            try {
                composite.publish(record(1));
            } catch (AnchorPublisherException ignored) {
            }
            assertThat(composite.dlqSize("flaky")).isEqualTo(1L);
            // Sleep past the 1ms backoff then trigger publish() again with a NEW record.
            Thread.sleep(10);
            composite.publish(record(2));
            // DLQ should be drained (retry of seq=1 succeeded) AND seq=2 published cleanly.
            assertThat(composite.dlqSize("flaky")).isEqualTo(0L);
            assertThat(calls.get()).isGreaterThanOrEqualTo(3);
        }
    }

    @Test
    void exhausted_retries_drop_to_final_failure_counter() throws Exception {
        AnchorPublisher bad =
                new AnchorPublisher() {
                    @Override
                    public void publish(AnchorRecord r) throws AnchorPublisherException {
                        throw new AnchorPublisherException("always fail");
                    }

                    @Override
                    public String publisherId() {
                        return "always-bad";
                    }
                };
        SimpleMeterRegistry mr = new SimpleMeterRegistry();
        try (CompositeAnchorPublisher composite =
                new CompositeAnchorPublisher(
                        "exhaust",
                        List.of(bad),
                        Duration.ofSeconds(5),
                        mr,
                        Executors.newSingleThreadExecutor(),
                        true,
                        new RetryPolicy(2, Duration.ofMillis(1), 1000))) {
            try {
                composite.publish(record(1));
            } catch (AnchorPublisherException ignored) {
            }
            assertThat(composite.dlqSize("always-bad")).isEqualTo(1L);
            Thread.sleep(10);
            // Second tick : drain finds seq=1 due, retries, fails again → exhausted (2 attempts).
            try {
                composite.publish(record(2));
            } catch (AnchorPublisherException ignored) {
            }
            assertThat(composite.dlqSize("always-bad")).isEqualTo(1L); // seq=2 enqueued, seq=1 exhausted
            assertThat(
                            mr.find("carvetrace_anchor_publisher_dead_letter_total")
                                    .tag("publisher_id", "always-bad")
                                    .counter()
                                    .count())
                    .isGreaterThanOrEqualTo(1.0);
        }
    }

    @Test
    void bounded_dlq_evicts_oldest_when_capacity_reached() throws Exception {
        AnchorPublisher bad =
                new AnchorPublisher() {
                    @Override
                    public void publish(AnchorRecord r) throws AnchorPublisherException {
                        throw new AnchorPublisherException("nope");
                    }

                    @Override
                    public String publisherId() {
                        return "bounded";
                    }
                };
        SimpleMeterRegistry mr = new SimpleMeterRegistry();
        // Capacity = 2, max-attempts = 100 so we don't drop via exhaustion.
        try (CompositeAnchorPublisher composite =
                new CompositeAnchorPublisher(
                        "cap-test",
                        List.of(bad),
                        Duration.ofSeconds(5),
                        mr,
                        Executors.newSingleThreadExecutor(),
                        true,
                        new RetryPolicy(100, Duration.ofHours(1), 2))) {
            for (int i = 0; i < 5; i++) {
                try {
                    composite.publish(record(i));
                } catch (AnchorPublisherException ignored) {
                }
            }
            // Queue cannot exceed 2 entries.
            assertThat(composite.dlqSize("bounded")).isEqualTo(2L);
            // Dropped-via-capacity increments the dead-letter counter.
            assertThat(
                            mr.find("carvetrace_anchor_publisher_dead_letter_total")
                                    .tag("publisher_id", "bounded")
                                    .counter()
                                    .count())
                    .isGreaterThanOrEqualTo(3.0);
        }
    }
}
