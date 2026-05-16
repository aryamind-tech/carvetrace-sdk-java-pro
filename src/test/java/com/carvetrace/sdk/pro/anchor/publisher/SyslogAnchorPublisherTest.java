/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.pro.anchor.publisher;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class SyslogAnchorPublisherTest {

    private static AnchorRecord record() {
        byte[] head = new byte[32];
        for (int i = 0; i < 32; i++) head[i] = (byte) i;
        return new AnchorRecord(
                42L,
                Instant.parse("2026-05-16T14:00:00Z"),
                head,
                "DigiCert TSA",
                "fake-token".getBytes(),
                "payments");
    }

    @Test
    void buildMessage_emits_rfc5424_envelope_with_structured_data() {
        SyslogAnchorPublisher pub =
                new SyslogAnchorPublisher(
                        "test", "localhost", 514, SyslogAnchorPublisher.Protocol.UDP);
        String msg = pub.buildMessage(record());
        // PRI = local0(16)*8 + info(6) = 134
        assertThat(msg).startsWith("<134>1 2026-05-16T14:00:00Z");
        assertThat(msg).contains("carvetrace-anchor");
        assertThat(msg).contains("seq=\"42\"");
        assertThat(msg).contains("tsa=\"DigiCert TSA\"");
        assertThat(msg).contains("producer=\"payments\"");
        // BOM + canonical JSON in MSG.
        assertThat(msg).contains("\"seq\":42");
        assertThat(msg).contains("\"producer_id\":\"payments\"");
    }

    @Test
    void rejects_invalid_facility_or_severity() {
        assertThatThrownBy(
                        () ->
                                new SyslogAnchorPublisher(
                                        "test", "localhost", 514,
                                        SyslogAnchorPublisher.Protocol.TCP,
                                        24, 6, "-", "-"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("facility");
        assertThatThrownBy(
                        () ->
                                new SyslogAnchorPublisher(
                                        "test", "localhost", 514,
                                        SyslogAnchorPublisher.Protocol.TCP,
                                        16, 8, "-", "-"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("severity");
    }

    @Test
    void rejects_out_of_range_port() {
        assertThatThrownBy(
                        () ->
                                new SyslogAnchorPublisher(
                                        "test", "localhost", 0, SyslogAnchorPublisher.Protocol.TCP))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(
                        () ->
                                new SyslogAnchorPublisher(
                                        "test", "localhost", 70_000,
                                        SyslogAnchorPublisher.Protocol.TCP))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void tcp_uses_octet_counting_framing() throws Exception {
        try (ServerSocket server = new ServerSocket(0)) {
            int port = server.getLocalPort();
            ExecutorService exec = Executors.newSingleThreadExecutor();
            Future<String> serverFuture =
                    exec.submit(
                            () -> {
                                try (Socket client = server.accept();
                                        BufferedReader r =
                                                new BufferedReader(
                                                        new InputStreamReader(
                                                                client.getInputStream(),
                                                                StandardCharsets.UTF_8))) {
                                    StringBuilder sb = new StringBuilder();
                                    char[] buf = new char[4096];
                                    int n;
                                    while ((n = r.read(buf)) > 0) {
                                        sb.append(buf, 0, n);
                                    }
                                    return sb.toString();
                                }
                            });
            SyslogAnchorPublisher pub =
                    new SyslogAnchorPublisher(
                            "tcp-test", "127.0.0.1", port, SyslogAnchorPublisher.Protocol.TCP);
            pub.publish(record());
            String received = serverFuture.get(5, TimeUnit.SECONDS);
            // Octet-counting framing : "<length> <message>"
            int spaceIdx = received.indexOf(' ');
            assertThat(spaceIdx).isGreaterThan(0);
            int declaredLength = Integer.parseInt(received.substring(0, spaceIdx));
            String body = received.substring(spaceIdx + 1);
            // The TCP frame length counts UTF-8 bytes, not chars ; the body string may include
            // the BOM which is 3 UTF-8 bytes vs 1 char. Use UTF-8 byte length.
            int bodyByteLength = body.getBytes(StandardCharsets.UTF_8).length;
            assertThat(bodyByteLength).isEqualTo(declaredLength);
            assertThat(body).contains("\"seq\":42");
            exec.shutdownNow();
        }
    }

    @Test
    void tcp_failure_surfaces_as_publisher_exception() {
        SyslogAnchorPublisher pub =
                new SyslogAnchorPublisher(
                        "tcp-bad", "127.0.0.1", 1, SyslogAnchorPublisher.Protocol.TCP);
        assertThatThrownBy(() -> pub.publish(record()))
                .isInstanceOf(AnchorPublisherException.class)
                .hasMessageContaining("transport failed");
    }
}
