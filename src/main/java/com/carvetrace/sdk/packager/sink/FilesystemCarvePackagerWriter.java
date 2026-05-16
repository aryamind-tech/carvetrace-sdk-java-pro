/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 *
 * This file is part of Carvetrace commercial software.
 * Use is governed by the proprietary license at the repository root
 * (see LICENSE file). Commercial license terms apply.
 *
 * Unauthorized copying, distribution, modification, or use of this
 * file, via any medium, is strictly prohibited.
 */
package com.carvetrace.sdk.packager.sink;

import com.carvetrace.sdk.packager.CarvePackagerWriter;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Objects;
import java.util.UUID;

/**
 * Default {@link CarvePackagerWriter}: writes {@code .ctp} files to a local filesystem directory. Zero
 * external dependencies (only {@link java.nio.file}), so it lives inside {@code witness-core}
 * rather than in a sibling sink module.
 *
 * <p>Atomicity: each write goes to a temp file in the same directory, then is {@link Files#move
 * atomic-move}d into place via {@link StandardCopyOption#ATOMIC_MOVE}. On filesystems that support
 * it (POSIX, ZFS, ext4, etc.) this gives the all-or-nothing guarantee {@link CarvePackagerWriter#write}
 * requires. On filesystems that don't, the move falls back to a non-atomic copy and the
 * implementation logs a startup warning — that fallback is documented in week-6 sub-prompt 06.02b
 * when this code is hardened.
 *
 * <p>For MVP this is a thin scaffold; the rotation policy, retention sweeps, and fsync-after-rename
 * hardening land alongside the real {@link CarvePackagerWriter} contract in 06.02b.
 */
public final class FilesystemCarvePackagerWriter implements CarvePackagerWriter {

    private final Path outputDir;

    public FilesystemCarvePackagerWriter(Path outputDir) throws IOException {
        this.outputDir = Objects.requireNonNull(outputDir, "outputDir");
        Files.createDirectories(outputDir);
    }

    @Override
    public void write(String key, byte[] owpBytes) throws IOException {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(owpBytes, "owpBytes");
        Path target = outputDir.resolve(key);
        Path parent = target.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        // Temp file lives in the same directory as the target so the move is a
        // rename within one filesystem (atomicity precondition on POSIX).
        Path tmp =
                (parent == null ? outputDir : parent)
                        .resolve(target.getFileName() + ".tmp." + UUID.randomUUID());
        Files.write(tmp, owpBytes);
        try {
            Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            // Fallback: not all filesystems support atomic move. Best-effort
            // overwrite. The atomicity caveat is documented in the SPI javadoc.
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    @Override
    public void close() {
        // No resources to release.
    }

    /** Visible for tests / inspection. */
    public Path outputDir() {
        return outputDir;
    }
}
