/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.pro.anchor.publisher;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import software.amazon.awssdk.awscore.exception.AwsErrorDetails;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.ObjectLockMode;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Exception;

class S3AnchorPublisherTest {

    private static AnchorRecord sample(long seq, String producer) {
        byte[] head = new byte[32];
        for (int i = 0; i < 32; i++) head[i] = (byte) i;
        return new AnchorRecord(
                seq,
                Instant.parse("2026-05-16T14:00:00Z"),
                head,
                "DigiCert TSA",
                "stub".getBytes(),
                producer);
    }

    @Test
    void key_format_uses_producer_date_seq() {
        S3Client client = mock(S3Client.class);
        S3AnchorPublisher pub =
                new S3AnchorPublisher(
                        "evidence",
                        client,
                        "carvetrace-evidence",
                        "anchors/",
                        ObjectLockMode.GOVERNANCE,
                        Duration.ofDays(365 * 7));
        String key = pub.buildKey(sample(42L, "payments-eu-west-3"));
        assertThat(key).isEqualTo("anchors/payments-eu-west-3/2026-05-16/anchor-42.json");
    }

    @Test
    void key_sanitizes_unfriendly_producer_id_chars() {
        S3Client client = mock(S3Client.class);
        S3AnchorPublisher pub =
                new S3AnchorPublisher("e", client, "b", "", null, null);
        String key = pub.buildKey(sample(1L, "weird id with spaces & slashes/"));
        assertThat(key).isEqualTo("weird_id_with_spaces___slashes_/2026-05-16/anchor-1.json");
    }

    @Test
    void publish_calls_put_object_with_object_lock_when_configured() throws Exception {
        S3Client client = mock(S3Client.class);
        S3AnchorPublisher pub =
                new S3AnchorPublisher(
                        "evidence",
                        client,
                        "carvetrace-evidence",
                        "anchors/",
                        ObjectLockMode.GOVERNANCE,
                        Duration.ofDays(7));
        pub.publish(sample(7L, "payments"));
        ArgumentCaptor<PutObjectRequest> rqCap = ArgumentCaptor.forClass(PutObjectRequest.class);
        verify(client).putObject(rqCap.capture(), any(RequestBody.class));
        PutObjectRequest rq = rqCap.getValue();
        assertThat(rq.bucket()).isEqualTo("carvetrace-evidence");
        assertThat(rq.key()).isEqualTo("anchors/payments/2026-05-16/anchor-7.json");
        assertThat(rq.objectLockMode()).isEqualTo(ObjectLockMode.GOVERNANCE);
        assertThat(rq.objectLockRetainUntilDate())
                .isAfter(Instant.parse("2026-05-22T00:00:00Z"));
        assertThat(rq.contentType()).isEqualTo("application/json");
    }

    @Test
    void publish_without_lock_mode_omits_retention_fields() throws Exception {
        S3Client client = mock(S3Client.class);
        S3AnchorPublisher pub = new S3AnchorPublisher("dev", client, "b", "", null, null);
        pub.publish(sample(1L, "p"));
        ArgumentCaptor<PutObjectRequest> rqCap = ArgumentCaptor.forClass(PutObjectRequest.class);
        verify(client).putObject(rqCap.capture(), any(RequestBody.class));
        PutObjectRequest rq = rqCap.getValue();
        assertThat(rq.objectLockMode()).isNull();
        assertThat(rq.objectLockRetainUntilDate()).isNull();
    }

    @Test
    void s3_exception_surfaces_as_publisher_exception_with_aws_error_code() {
        S3Client client = mock(S3Client.class);
        S3Exception boom =
                (S3Exception)
                        S3Exception.builder()
                                .awsErrorDetails(
                                        AwsErrorDetails.builder()
                                                .errorCode("AccessDenied")
                                                .errorMessage("not allowed")
                                                .build())
                                .build();
        when(client.putObject(any(PutObjectRequest.class), any(RequestBody.class))).thenThrow(boom);
        S3AnchorPublisher pub =
                new S3AnchorPublisher(
                        "evidence",
                        client,
                        "carvetrace-evidence",
                        "anchors/",
                        ObjectLockMode.GOVERNANCE,
                        Duration.ofDays(7));
        assertThatThrownBy(() -> pub.publish(sample(1L, "p")))
                .isInstanceOf(AnchorPublisherException.class)
                .hasMessageContaining("AccessDenied")
                .hasMessageContaining("not allowed");
    }

    @Test
    void blank_bucket_rejected() {
        S3Client client = mock(S3Client.class);
        assertThatThrownBy(
                        () ->
                                new S3AnchorPublisher(
                                        "e", client, "  ", "anchors/", null, null))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
