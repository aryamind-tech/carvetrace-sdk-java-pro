/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.packager.sink;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FilesystemCarvePackagerWriterTest {

    @Test
    void write_creates_file_with_key_name(@TempDir Path tmp) throws IOException {
        try (FilesystemCarvePackagerWriter w = new FilesystemCarvePackagerWriter(tmp)) {
            w.write("witness-001.ctp", "hello world".getBytes());
        }
        Path expected = tmp.resolve("witness-001.ctp");
        assertTrue(Files.exists(expected));
        assertArrayEquals("hello world".getBytes(), Files.readAllBytes(expected));
    }

    @Test
    void multiple_writes_create_multiple_files(@TempDir Path tmp) throws IOException {
        try (FilesystemCarvePackagerWriter w = new FilesystemCarvePackagerWriter(tmp)) {
            w.write("a.ctp", new byte[]{1, 2, 3});
            w.write("b.ctp", new byte[]{4, 5, 6});
            w.write("c.ctp", new byte[]{7, 8});
        }
        assertEquals(3, Files.list(tmp).count());
    }

    @Test
    void null_output_dir_rejected() {
        assertThrows(NullPointerException.class, () -> new FilesystemCarvePackagerWriter(null));
    }

    @Test
    void null_key_rejected(@TempDir Path tmp) throws IOException {
        try (FilesystemCarvePackagerWriter w = new FilesystemCarvePackagerWriter(tmp)) {
            assertThrows(NullPointerException.class, () -> w.write(null, new byte[0]));
        }
    }

    @Test
    void creates_parent_dir_if_missing(@TempDir Path tmp) throws IOException {
        Path nested = tmp.resolve("a/b/c");
        try (FilesystemCarvePackagerWriter w = new FilesystemCarvePackagerWriter(nested)) {
            assertTrue(Files.isDirectory(nested));
            w.write("x.ctp", new byte[]{1});
        }
        assertTrue(Files.exists(nested.resolve("x.ctp")));
    }
}
