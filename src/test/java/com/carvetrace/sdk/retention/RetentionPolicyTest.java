/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.retention;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import java.time.Duration;
import org.junit.jupiter.api.Test;

class RetentionPolicyTest {

    @Test void older_than_days() {
        RetentionPolicy p = RetentionPolicy.fromYaml("kind: older_than\nage_days: 540\n");
        assertEquals(RetentionPolicy.Kind.OLDER_THAN, p.kind());
        assertEquals(Duration.ofDays(540), p.age());
    }

    @Test void older_than_hours() {
        RetentionPolicy p = RetentionPolicy.fromYaml("kind: older_than\nage_hours: 72\n");
        assertEquals(Duration.ofHours(72), p.age());
    }

    @Test void keep_last_count() {
        RetentionPolicy p = RetentionPolicy.fromYaml("kind: keep_last\ncount: 1000000\n");
        assertEquals(RetentionPolicy.Kind.KEEP_LAST, p.kind());
        assertEquals(1_000_000L, p.count());
    }

    @Test void between_range() {
        RetentionPolicy p = RetentionPolicy.fromYaml("kind: between\nstart_hlc: 1000\nend_hlc: 2000\n");
        assertEquals(RetentionPolicy.Kind.BETWEEN, p.kind());
        assertEquals(1000L, p.startHlc());
        assertEquals(2000L, p.endHlc());
    }

    @Test void unknown_kind_throws() {
        assertThrows(IllegalArgumentException.class, () ->
                RetentionPolicy.fromYaml("kind: forever\n"));
    }

    @Test void missing_kind_throws() {
        assertThrows(IllegalArgumentException.class, () ->
                RetentionPolicy.fromYaml("count: 1000\n"));
    }

    @Test void programmatic_factories() {
        assertEquals(Duration.ofDays(30), RetentionPolicy.olderThan(Duration.ofDays(30)).age());
        assertEquals(500L, RetentionPolicy.keepLast(500).count());
        assertEquals(100L, RetentionPolicy.between(100, 200).startHlc());
    }

    @Test void invalid_count_rejected() {
        assertThrows(IllegalArgumentException.class, () -> RetentionPolicy.keepLast(-1));
    }

    @Test void invalid_range_rejected() {
        assertThrows(IllegalArgumentException.class, () -> RetentionPolicy.between(200, 100));
    }
}
