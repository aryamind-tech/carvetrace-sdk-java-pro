/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.pro.anchor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.carvetrace.protocol.event.CarveEvent;
import com.carvetrace.protocol.event.EventHash;
import com.carvetrace.protocol.lifecycle.LifecycleSchemaHashes;
import com.carvetrace.protocol.lifecycle.proto.ExternalTimeAnchor;
import com.carvetrace.protocol.lifecycle.proto.LifecycleEvent;
import com.carvetrace.protocol.producer.WriteResult;
import com.carvetrace.sdk.chain.ProducerContext;
import com.carvetrace.verify.tsa.TsaClient;
import com.carvetrace.verify.tsa.TsaException;
import java.io.IOException;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class TsaAnchorChainEmitterTest {

    @Test
    void emit_writes_external_time_anchor_payload() throws Exception {
        TsaClient client = mock(TsaClient.class);
        byte[] token = new byte[] {0x30, (byte) 0x82, 0x01, 0x00};
        when(client.requestToken(any())).thenReturn(new TsaClient.TsaResult("test-tsa", token));
        ProducerContext ctx = mock(ProducerContext.class);
        byte[] head = new byte[32];
        for (int i = 0; i < 32; i++) head[i] = (byte) i;
        when(ctx.currentHead()).thenReturn(new EventHash(head));
        CarveEvent written =
                new CarveEvent(
                        new EventHash(new byte[32]),
                        new EventHash(head),
                        1L,
                        new byte[32],
                        new byte[32],
                        new byte[0],
                        new byte[0],
                        List.of());
        when(ctx.writeEvent(any(byte[].class), any(byte[].class), any())).thenReturn(new WriteResult.Written(written));

        TsaAnchorChainEmitter emitter =
                new TsaAnchorChainEmitter(
                        client, Clock.fixed(Instant.parse("2026-05-16T10:00:00Z"), ZoneOffset.UTC));
        CarveEvent result = emitter.emit(ctx);

        // Verify the TSA was called with SHA-256(head).
        byte[] expectedImprint = MessageDigest.getInstance("SHA-256").digest(head);
        verify(client).requestToken(eq(expectedImprint));

        // Inspect the bytes handed to writeEvent.
        ArgumentCaptor<byte[]> payloadCap = ArgumentCaptor.forClass(byte[].class);
        ArgumentCaptor<byte[]> schemaCap = ArgumentCaptor.forClass(byte[].class);
        verify(ctx)
                .writeEvent(payloadCap.capture(), schemaCap.capture(), any());
        assertThat(schemaCap.getValue()).isEqualTo(LifecycleSchemaHashes.EXTERNAL_TIME_ANCHOR);
        LifecycleEvent lc = LifecycleEvent.parseFrom(payloadCap.getValue());
        assertThat(lc.hasExternalTimeAnchor()).isTrue();
        ExternalTimeAnchor anchor = lc.getExternalTimeAnchor();
        assertThat(anchor.getAnchoredChainHash().toByteArray()).isEqualTo(head);
        assertThat(anchor.getRfc3161Token().toByteArray()).isEqualTo(token);
        assertThat(anchor.getTsaIdentity()).isEqualTo("test-tsa");
        // anchored_hlc reflects the fixed clock.
        assertThat(anchor.getAnchoredHlc())
                .isEqualTo(Instant.parse("2026-05-16T10:00:00Z").toEpochMilli());
        assertThat(result).isSameAs(written);
    }

    @Test
    void emit_propagates_tsa_failure() throws Exception {
        TsaClient client = mock(TsaClient.class);
        when(client.requestToken(any())).thenThrow(new TsaException("TSA unreachable"));
        ProducerContext ctx = mock(ProducerContext.class);
        when(ctx.currentHead()).thenReturn(new EventHash(new byte[32]));
        TsaAnchorChainEmitter emitter = new TsaAnchorChainEmitter(client);
        try {
            emitter.emit(ctx);
            org.junit.jupiter.api.Assertions.fail("expected TsaException");
        } catch (TsaException expected) {
            assertThat(expected.getMessage()).contains("TSA unreachable");
        }
    }

    @Test
    void emit_wraps_unexpected_write_result_as_io_exception() throws Exception {
        TsaClient client = mock(TsaClient.class);
        when(client.requestToken(any())).thenReturn(new TsaClient.TsaResult("tsa", new byte[1]));
        ProducerContext ctx = mock(ProducerContext.class);
        when(ctx.currentHead()).thenReturn(new EventHash(new byte[32]));
        when(ctx.writeEvent(any(byte[].class), any(byte[].class), any()))
                .thenReturn(new WriteResult.Deduplicated(null));
        TsaAnchorChainEmitter emitter = new TsaAnchorChainEmitter(client);
        try {
            emitter.emit(ctx);
            org.junit.jupiter.api.Assertions.fail("expected IOException");
        } catch (IOException expected) {
            assertThat(expected.getMessage()).contains("unexpected result");
        }
    }
}
