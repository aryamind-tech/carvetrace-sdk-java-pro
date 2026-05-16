/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 *
 * This file is part of CarveTrace commercial software.
 * Use is governed by the proprietary license at the repository root
 * (see LICENSE file). Commercial license terms apply.
 */
package com.carvetrace.sdk.retention;

import java.time.Duration;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Retention policy DSL — age-based / count-based / time-range. Loaded from YAML at the CLI
 * boundary ; programmatic factories let library callers build policies directly.
 *
 * <p>Round 2 amendment defaults : YAML DSL is the canonical input. The YAML parser
 * here is minimal — operators with complex policies should use a real YAML lib upstream
 * and call the programmatic factory methods.
 *
 * @since 0.2.0 (REPACKAGING.FULL step 25)
 */
public final class RetentionPolicy {

    public enum Kind { OLDER_THAN, KEEP_LAST, BETWEEN }

    private final Kind kind;
    private final Duration age;
    private final long count;
    private final long startHlc;
    private final long endHlc;
    private final String yamlSource;

    private RetentionPolicy(Kind kind, Duration age, long count, long startHlc, long endHlc, String yamlSource) {
        this.kind = kind;
        this.age = age;
        this.count = count;
        this.startHlc = startHlc;
        this.endHlc = endHlc;
        this.yamlSource = yamlSource == null ? "" : yamlSource;
    }

    public static RetentionPolicy olderThan(Duration age) {
        return new RetentionPolicy(Kind.OLDER_THAN, Objects.requireNonNull(age), 0, 0, 0, "");
    }

    public static RetentionPolicy keepLast(long count) {
        if (count < 0) throw new IllegalArgumentException("count must be >= 0");
        return new RetentionPolicy(Kind.KEEP_LAST, null, count, 0, 0, "");
    }

    public static RetentionPolicy between(long startHlc, long endHlc) {
        if (endHlc < startHlc) throw new IllegalArgumentException("endHlc must be >= startHlc");
        return new RetentionPolicy(Kind.BETWEEN, null, 0, startHlc, endHlc, "");
    }

    /**
     * Minimal YAML parser. Recognised keys :
     * <pre>
     * kind: older_than | keep_last | between
     * # kind=older_than :
     * age_days: 540   # OR age_hours / age_minutes
     * # kind=keep_last :
     * count: 1000000
     * # kind=between :
     * start_hlc: ...
     * end_hlc: ...
     * </pre>
     */
    public static RetentionPolicy fromYaml(String yaml) {
        Objects.requireNonNull(yaml, "yaml");
        String kindStr = matchKey(yaml, "kind");
        if (kindStr == null) {
            throw new IllegalArgumentException("YAML missing required key 'kind'");
        }
        switch (kindStr.toLowerCase()) {
            case "older_than": {
                String days = matchKey(yaml, "age_days");
                String hours = matchKey(yaml, "age_hours");
                String minutes = matchKey(yaml, "age_minutes");
                Duration age;
                if (days != null) age = Duration.ofDays(Long.parseLong(days.trim()));
                else if (hours != null) age = Duration.ofHours(Long.parseLong(hours.trim()));
                else if (minutes != null) age = Duration.ofMinutes(Long.parseLong(minutes.trim()));
                else throw new IllegalArgumentException("older_than requires age_days/age_hours/age_minutes");
                RetentionPolicy p = olderThan(age);
                return new RetentionPolicy(p.kind, p.age, 0, 0, 0, yaml);
            }
            case "keep_last": {
                String count = matchKey(yaml, "count");
                if (count == null) throw new IllegalArgumentException("keep_last requires count");
                RetentionPolicy p = keepLast(Long.parseLong(count.trim()));
                return new RetentionPolicy(p.kind, null, p.count, 0, 0, yaml);
            }
            case "between": {
                String s = matchKey(yaml, "start_hlc");
                String e = matchKey(yaml, "end_hlc");
                if (s == null || e == null) throw new IllegalArgumentException("between requires start_hlc + end_hlc");
                RetentionPolicy p = between(Long.parseLong(s.trim()), Long.parseLong(e.trim()));
                return new RetentionPolicy(p.kind, null, 0, p.startHlc, p.endHlc, yaml);
            }
            default:
                throw new IllegalArgumentException("unknown kind: " + kindStr);
        }
    }

    private static String matchKey(String yaml, String key) {
        Matcher m = Pattern.compile("^" + Pattern.quote(key) + "\\s*:\\s*(.+?)\\s*$",
                Pattern.MULTILINE).matcher(yaml);
        return m.find() ? m.group(1) : null;
    }

    public Kind kind() { return kind; }
    public Duration age() { return age; }
    public long count() { return count; }
    public long startHlc() { return startHlc; }
    public long endHlc() { return endHlc; }
    public String yamlSource() { return yamlSource; }
}
