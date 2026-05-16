/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.pro.anchor.publisher;

import java.io.IOException;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.format.DateTimeFormatter;
import java.util.HexFormat;
import java.util.Objects;

/**
 * v0.2.7+ — RFC 5424 syslog publisher. Pure Java, no extra dependencies. Supports both UDP
 * (best-effort, no retry) and TCP (octet-counting per RFC 6587).
 *
 * <p>Message format :
 *
 * <pre>
 * &lt;PRI&gt;1 TIMESTAMP HOSTNAME carvetrace-anchor PROC-ID MSG-ID
 *     [carvetrace seq="..." chain_hash="..." tsa="..." producer="..." token_sha256="..."]
 *     &lt;canonical-json-body&gt;
 * </pre>
 *
 * <p>The MSG body is the canonical {@link AnchorRecordJson} encoding so syslog ingesters can
 * pipe the line into ELK / Splunk / Datadog ingest without re-encoding. The structured-data
 * block carries quick-filter fields for the SD-friendly destinations.
 *
 * <p>Facility defaults to {@code local0} (16) and severity to {@code info} (6) — yielding
 * PRI=134. Operators override via constructor.
 */
public final class SyslogAnchorPublisher implements AnchorPublisher {

    /** RFC 5424 transport choices. */
    public enum Protocol {
        UDP,
        TCP
    }

    private static final DateTimeFormatter RFC5424_TS =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss'Z'");

    private final String publisherId;
    private final String host;
    private final int port;
    private final Protocol protocol;
    private final int pri;
    private final String hostnameField;
    private final String procId;

    public SyslogAnchorPublisher(
            String publisherId, String host, int port, Protocol protocol) {
        this(publisherId, host, port, protocol, 16, 6, "-", "-");
    }

    public SyslogAnchorPublisher(
            String publisherId,
            String host,
            int port,
            Protocol protocol,
            int facility,
            int severity,
            String hostnameField,
            String procId) {
        this.publisherId = Objects.requireNonNull(publisherId, "publisherId");
        this.host = Objects.requireNonNull(host, "host");
        if (port <= 0 || port > 65_535) {
            throw new IllegalArgumentException("port out of range: " + port);
        }
        this.port = port;
        this.protocol = Objects.requireNonNull(protocol, "protocol");
        if (facility < 0 || facility > 23) {
            throw new IllegalArgumentException("facility must be 0..23, got " + facility);
        }
        if (severity < 0 || severity > 7) {
            throw new IllegalArgumentException("severity must be 0..7, got " + severity);
        }
        this.pri = facility * 8 + severity;
        this.hostnameField = (hostnameField == null || hostnameField.isBlank()) ? "-" : hostnameField;
        this.procId = (procId == null || procId.isBlank()) ? "-" : procId;
    }

    @Override
    public void publish(AnchorRecord record) throws AnchorPublisherException {
        Objects.requireNonNull(record, "record");
        String message = buildMessage(record);
        try {
            if (protocol == Protocol.UDP) {
                sendUdp(message);
            } else {
                sendTcp(message);
            }
        } catch (IOException e) {
            throw new AnchorPublisherException(
                    "syslog publisher " + publisherId + " transport failed: " + e.getMessage(), e);
        }
    }

    @Override
    public String publisherId() {
        return publisherId;
    }

    String buildMessage(AnchorRecord record) {
        String timestamp = RFC5424_TS.format(record.anchoredAt().atOffset(java.time.ZoneOffset.UTC));
        String tokenSha256 = sha256Hex(record.tsaTokenDer());
        StringBuilder sb = new StringBuilder(512);
        sb.append('<').append(pri).append(">1 ");
        sb.append(timestamp).append(' ');
        sb.append(escapeHeader(hostnameField)).append(' ');
        sb.append("carvetrace-anchor").append(' ');
        sb.append(escapeHeader(procId)).append(' ');
        sb.append('-').append(' '); // MSG-ID
        // Structured data block (carvetrace@<PRIVATE_ENTERPRISE_NUMBER_PLACEHOLDER>).
        sb.append("[carvetrace@99999 ")
                .append("seq=\"")
                .append(record.seq())
                .append("\" chain_hash=\"")
                .append(HexFormat.of().formatHex(record.anchoredChainHash()))
                .append("\" tsa=\"")
                .append(escapeSd(record.tsaAuthoritySubject()))
                .append("\" producer=\"")
                .append(escapeSd(record.producerId()))
                .append("\" token_sha256=\"")
                .append(tokenSha256)
                .append("\"]");
        sb.append(' ');
        // BOM + MSG body (canonical JSON ; UTF-8 BOM signals UTF-8 per RFC 5424 §6.4).
        sb.append('﻿');
        sb.append(AnchorRecordJson.encode(record));
        return sb.toString();
    }

    private void sendUdp(String message) throws IOException {
        byte[] bytes = message.getBytes(StandardCharsets.UTF_8);
        try (DatagramSocket sock = new DatagramSocket()) {
            DatagramPacket packet =
                    new DatagramPacket(bytes, bytes.length, InetAddress.getByName(host), port);
            sock.send(packet);
        }
    }

    private void sendTcp(String message) throws IOException {
        byte[] bytes = message.getBytes(StandardCharsets.UTF_8);
        // RFC 6587 octet-counting framing : "<length> <message>"
        byte[] header = (bytes.length + " ").getBytes(StandardCharsets.US_ASCII);
        try (Socket socket = new Socket(host, port);
                OutputStream out = socket.getOutputStream()) {
            out.write(header);
            out.write(bytes);
            out.flush();
        }
    }

    private static String escapeHeader(String s) {
        if (s == null) return "-";
        // Header fields cannot contain spaces ; replace with '_'.
        return s.replace(' ', '_').replace('\n', '_');
    }

    private static String escapeSd(String s) {
        if (s == null) return "";
        // RFC 5424 §6.3.3 — escape ", \, and ] inside SD-PARAM-VALUE.
        StringBuilder sb = new StringBuilder(s.length() + 8);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '"' || c == '\\' || c == ']') {
                sb.append('\\');
            }
            sb.append(c);
        }
        return sb.toString();
    }

    private static String sha256Hex(byte[] bytes) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(bytes);
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}
