package io.th0rgal.oraxen.api;

import io.th0rgal.oraxen.utils.VirtualFile;
import io.th0rgal.oraxen.utils.ZipUtils;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

class OraxenPackTest {

    @Test
    void localFilesKeepContentForDeferredZipWriting(@TempDir Path tempDir) throws Exception {
        byte[] content = {0, 1, 2, 3, 4};
        Path source = tempDir.resolve("custom.bin");
        Files.write(source, content);
        VirtualFile virtualFile = VirtualFile.fromFile("assets/test", source);

        ByteArrayOutputStream zipBytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(zipBytes)) {
            ZipUtils.addToZip(virtualFile.getPath(), virtualFile.getInputStream(), zip);
        }

        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(zipBytes.toByteArray()))) {
            ZipEntry entry = zip.getNextEntry();
            assertNotNull(entry);
            assertEquals(virtualFile.getPath(), entry.getName());
            assertArrayEquals(content, zip.readAllBytes());
            assertNull(zip.getNextEntry());
        }
    }
}
