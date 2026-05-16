/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.pro.anchor.publisher;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.EnumSet;
import java.util.Objects;
import java.util.Set;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * v0.2.7 — append-only file publisher. Writes one JSONL line per anchor into
 * {@code <dir>/anchors-YYYY-MM-DD.jsonl}, where the date is derived from the record's
 * {@code anchoredAt} (UTC) so a daily rotation is implicit. Useful for customers that rsync
 * a local mount to their own infra, or for development setups.
 *
 * <p>Permissions when the JVM runs on a POSIX filesystem : files are created with mode
 * {@code 0640} (owner read/write, group read, others none). On non-POSIX systems the mode set
 * is best-effort and silently skipped.
 */
public final class FileAnchorPublisher implements AnchorPublisher {

    private static final Logger LOG = Logger.getLogger(FileAnchorPublisher.class.getName());

    private static final Set<PosixFilePermission> PERMS_0640 =
            EnumSet.of(
                    PosixFilePermission.OWNER_READ,
                    PosixFilePermission.OWNER_WRITE,
                    PosixFilePermission.GROUP_READ);

    private final String publisherId;
    private final Path directory;

    public FileAnchorPublisher(String publisherId, Path directory) throws IOException {
        this.publisherId = Objects.requireNonNull(publisherId, "publisherId");
        this.directory = Objects.requireNonNull(directory, "directory");
        Files.createDirectories(directory);
    }

    @Override
    public void publish(AnchorRecord record) throws AnchorPublisherException {
        Objects.requireNonNull(record, "record");
        LocalDate day = record.anchoredAt().atOffset(ZoneOffset.UTC).toLocalDate();
        Path target = directory.resolve("anchors-" + day + ".jsonl");
        String line = AnchorRecordJson.encode(record) + "\n";
        try {
            boolean isNew = !Files.exists(target);
            Files.writeString(
                    target,
                    line,
                    StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.APPEND);
            if (isNew) trySetPosixPermissions(target);
        } catch (IOException e) {
            throw new AnchorPublisherException(
                    "file anchor publisher " + publisherId + " failed to append to " + target, e);
        }
    }

    @Override
    public String publisherId() {
        return publisherId;
    }

    public Path directory() {
        return directory;
    }

    private static void trySetPosixPermissions(Path file) {
        try {
            Files.setPosixFilePermissions(file, PERMS_0640);
        } catch (UnsupportedOperationException ignored) {
            // Non-POSIX filesystem (Windows etc.) — best-effort, leave default permissions.
        } catch (IOException e) {
            LOG.log(
                    Level.FINE,
                    "Could not apply POSIX 0640 to " + file + ": " + e.getMessage());
        } catch (RuntimeException e) {
            // Catch unsupported-perms exceptions on exotic FS without aborting the publish.
            LOG.log(Level.FINE, "Permission setting skipped: " + e.getMessage());
        }
        // Belt-and-braces: also use the predefined PosixFilePermissions API factory so the
        // constants stay readable in stack traces.
        @SuppressWarnings("unused")
        String unused = PosixFilePermissions.toString(PERMS_0640);
    }
}
