/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.pro.anchor.publisher;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Objects;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.ObjectLockMode;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Exception;

/**
 * v0.2.11 — writes each anchor record to a customer-controlled S3 bucket (or S3-compatible
 * endpoint : MinIO, Cloudflare R2, Wasabi). Object-lock retention is set per-object so the
 * customer's bucket policy enforces write-once semantics — the cryptographic surface for
 * scenario 5 (chain rewrite under compromised producer key).
 *
 * <p>Path : {@code <bucket>/<prefix>/<producer-id>/<anchored-at-iso-date>/anchor-<seq>.json}.
 *
 * <p>The {@link S3Client} is supplied by the caller — the publisher does NOT construct credential
 * providers or region clients. Customer-side decisions about IAM identity, region pinning, and
 * STS/role assumption stay in their hands.
 */
public final class S3AnchorPublisher implements AnchorPublisher {

    private static final DateTimeFormatter ISO_DATE = DateTimeFormatter.ISO_LOCAL_DATE;

    private final String publisherId;
    private final S3Client s3Client;
    private final String bucket;
    private final String prefix;
    private final ObjectLockMode lockMode;
    private final Duration retention;

    public S3AnchorPublisher(
            String publisherId,
            S3Client s3Client,
            String bucket,
            String prefix,
            ObjectLockMode lockMode,
            Duration retention) {
        this.publisherId = Objects.requireNonNull(publisherId, "publisherId");
        this.s3Client = Objects.requireNonNull(s3Client, "s3Client");
        this.bucket = Objects.requireNonNull(bucket, "bucket");
        if (bucket.isBlank()) {
            throw new IllegalArgumentException("bucket must not be blank");
        }
        this.prefix = prefix == null ? "" : normalisePrefix(prefix);
        this.lockMode = lockMode;
        this.retention = retention;
    }

    @Override
    public void publish(AnchorRecord record) throws AnchorPublisherException {
        Objects.requireNonNull(record, "record");
        String key = buildKey(record);
        String body = AnchorRecordJson.encode(record);
        PutObjectRequest.Builder rq =
                PutObjectRequest.builder()
                        .bucket(bucket)
                        .key(key)
                        .contentType("application/json");
        if (lockMode != null) {
            rq.objectLockMode(lockMode);
            if (retention != null && !retention.isZero() && !retention.isNegative()) {
                rq.objectLockRetainUntilDate(Instant.now().plus(retention));
            }
        }
        try {
            s3Client.putObject(
                    rq.build(),
                    RequestBody.fromBytes(body.getBytes(StandardCharsets.UTF_8)));
        } catch (S3Exception e) {
            throw new AnchorPublisherException(
                    "S3 publisher "
                            + publisherId
                            + " putObject failed for s3://"
                            + bucket
                            + "/"
                            + key
                            + " : "
                            + e.awsErrorDetails().errorCode()
                            + " "
                            + e.awsErrorDetails().errorMessage(),
                    e);
        } catch (Exception e) {
            throw new AnchorPublisherException(
                    "S3 publisher " + publisherId + " I/O failure: " + e.getMessage(), e);
        }
    }

    @Override
    public String publisherId() {
        return publisherId;
    }

    public String bucket() {
        return bucket;
    }

    public String prefix() {
        return prefix;
    }

    String buildKey(AnchorRecord record) {
        String day = ISO_DATE.format(record.anchoredAt().atOffset(ZoneOffset.UTC));
        StringBuilder sb = new StringBuilder();
        if (!prefix.isEmpty()) sb.append(prefix);
        sb.append(sanitize(record.producerId())).append('/');
        sb.append(day).append('/');
        sb.append("anchor-").append(record.seq()).append(".json");
        return sb.toString();
    }

    private static String normalisePrefix(String p) {
        String trimmed = p.trim();
        if (trimmed.isEmpty()) return "";
        return trimmed.endsWith("/") ? trimmed : trimmed + "/";
    }

    /** Replace S3-unfriendly characters in the producer-id segment of the key. */
    private static String sanitize(String s) {
        return s == null ? "unknown" : s.replaceAll("[^A-Za-z0-9._\\-]", "_");
    }
}
