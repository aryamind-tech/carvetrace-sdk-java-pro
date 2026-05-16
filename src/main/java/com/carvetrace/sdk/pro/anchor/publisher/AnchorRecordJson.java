/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.pro.anchor.publisher;

import java.util.Base64;

/**
 * Shared canonical JSON encoding for {@link AnchorRecord} so every publisher emits the same
 * bytes for the same record. Hand-rolled string encoding ; no Jackson dependency.
 *
 * <p>The encoding is stable : field order, escaping, and base64 alphabet are fixed so HMAC
 * signers and S3 idempotency keys remain deterministic across producer restarts.
 */
public final class AnchorRecordJson {

    private AnchorRecordJson() {}

    public static String encode(AnchorRecord record) {
        StringBuilder sb = new StringBuilder(384);
        sb.append('{');
        appendField(sb, "seq", Long.toString(record.seq()));
        sb.append(',');
        appendString(sb, "anchored_at", record.anchoredAt().toString());
        sb.append(',');
        appendString(
                sb,
                "anchored_chain_hash_hex",
                bytesToHex(record.anchoredChainHash()));
        sb.append(',');
        appendString(sb, "tsa_authority_subject", record.tsaAuthoritySubject());
        sb.append(',');
        appendString(
                sb,
                "tsa_token_der_base64",
                Base64.getEncoder().encodeToString(record.tsaTokenDer()));
        sb.append(',');
        appendString(sb, "producer_id", record.producerId());
        sb.append('}');
        return sb.toString();
    }

    private static void appendField(StringBuilder sb, String name, String literal) {
        sb.append('"').append(name).append("\":").append(literal);
    }

    private static void appendString(StringBuilder sb, String name, String value) {
        sb.append('"').append(name).append("\":\"");
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        sb.append('"');
    }

    private static String bytesToHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(String.format("%02x", b & 0xff));
        }
        return sb.toString();
    }
}
