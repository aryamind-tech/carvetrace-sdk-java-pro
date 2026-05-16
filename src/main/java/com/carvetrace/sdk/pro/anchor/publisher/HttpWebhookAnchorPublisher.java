/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.pro.anchor.publisher;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Objects;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * v0.2.7 — POST JSON payload to a configurable URL, HMAC-SHA256 signed with a shared secret.
 *
 * <p>Integrates with Splunk HEC, Datadog Logs, Elasticsearch ingest pipelines, and any
 * custom webhook endpoint the customer operates. Status code semantics :
 *
 * <ul>
 *   <li>{@code 2xx} — success.
 *   <li>{@code 4xx} (except 429) — permanent failure ; do not retry, throw immediately. Caller's
 *       retry policy still applies but the publisher signals "no point retrying".
 *   <li>{@code 429} or {@code 5xx} — transient failure ; throw so the caller's retry policy
 *       can run a backoff.
 *   <li>I/O exception, timeout — transient ; same as 5xx.
 * </ul>
 */
public final class HttpWebhookAnchorPublisher implements AnchorPublisher {

    private final String publisherId;
    private final URI endpoint;
    private final String hmacSecret;
    private final String producerIdHeaderValue;
    private final HttpClient httpClient;
    private final Duration requestTimeout;

    public HttpWebhookAnchorPublisher(
            String publisherId,
            URI endpoint,
            String hmacSecret,
            String producerIdHeaderValue,
            Duration requestTimeout) {
        this(
                publisherId,
                endpoint,
                hmacSecret,
                producerIdHeaderValue,
                requestTimeout,
                HttpClient.newBuilder().connectTimeout(requestTimeout).build());
    }

    HttpWebhookAnchorPublisher(
            String publisherId,
            URI endpoint,
            String hmacSecret,
            String producerIdHeaderValue,
            Duration requestTimeout,
            HttpClient httpClient) {
        this.publisherId = Objects.requireNonNull(publisherId, "publisherId");
        this.endpoint = Objects.requireNonNull(endpoint, "endpoint");
        this.hmacSecret = Objects.requireNonNull(hmacSecret, "hmacSecret");
        if (hmacSecret.length() < 16) {
            throw new IllegalArgumentException(
                    "hmacSecret must be at least 16 chars ; got " + hmacSecret.length());
        }
        this.producerIdHeaderValue = producerIdHeaderValue == null ? "" : producerIdHeaderValue;
        this.requestTimeout = Objects.requireNonNull(requestTimeout, "requestTimeout");
        this.httpClient = Objects.requireNonNull(httpClient, "httpClient");
    }

    @Override
    public void publish(AnchorRecord record) throws AnchorPublisherException {
        String body = AnchorRecordJson.encode(record);
        String signature = hmacSha256Hex(hmacSecret, body);
        HttpRequest request =
                HttpRequest.newBuilder(endpoint)
                        .timeout(requestTimeout)
                        .header("Content-Type", "application/json")
                        .header("X-CarveTrace-Signature", "sha256=" + signature)
                        .header("X-CarveTrace-Producer-Id", producerIdHeaderValue)
                        .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                        .build();
        HttpResponse<String> response;
        try {
            response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (java.io.IOException ioe) {
            throw new AnchorPublisherException(
                    "webhook publisher " + publisherId + " I/O error: " + ioe.getMessage(), ioe);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            throw new AnchorPublisherException(
                    "webhook publisher " + publisherId + " interrupted", ie);
        }
        int status = response.statusCode();
        if (status >= 200 && status < 300) {
            return;
        }
        boolean transientFailure = status == 429 || (status >= 500 && status < 600);
        String reason =
                "webhook publisher "
                        + publisherId
                        + " HTTP "
                        + status
                        + (transientFailure ? " (transient, retryable)" : " (permanent)")
                        + " : "
                        + truncate(response.body(), 200);
        throw new AnchorPublisherException(reason);
    }

    @Override
    public String publisherId() {
        return publisherId;
    }

    /** Visible for tests. */
    static String hmacSha256Hex(String secret, String payload) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] sig = mac.doFinal(payload.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(sig);
        } catch (Exception e) {
            throw new IllegalStateException("HMAC-SHA256 init failed: " + e.getMessage(), e);
        }
    }

    private static String truncate(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max) + "...";
    }
}
