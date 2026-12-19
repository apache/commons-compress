package org.apache.commons.compress.archivers.zip;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.zip.ZipException;

import org.apache.commons.compress.AbstractTempDirTest;
import org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry;
import org.apache.commons.compress.archivers.sevenz.SevenZFile;
import org.apache.commons.io.channels.ByteArraySeekableByteChannel;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnJre;
import org.junit.jupiter.api.condition.JRE;

import static org.apache.commons.compress.archivers.zip.ZipJavaUtilZip64CompatibilityTest.*;
import static org.junit.jupiter.api.Assertions.*;

/** This tests our test zip file validator itself */
class ZipJavaUtilFixtureCompatibilityTest extends AbstractTempDirTest {

    private static final String HUGE_ENTRY_IN_SMALL_ZIP_7Z = "huge-entry-in-small.zip.7z";

    private File createTempZipFile(final String testEntryName) throws IOException {
        final String fixture = HUGE_ENTRY_IN_SMALL_ZIP_7Z;
        try (InputStream input = getClass().getResourceAsStream(fixture)) {
            assertNotNull(input, fixture);
            final ByteArraySeekableByteChannel ch =
                ByteArraySeekableByteChannel.builder().setInputStream(input).get();
            // A 7zip solid archive was used here to save space in test resources
            try (SevenZFile zip = SevenZFile.builder().setChannel(ch).get();) {
                for (;;) {
                    final SevenZArchiveEntry entry = zip.getNextEntry();
                    assertNotNull(entry, testEntryName);
                    if (entry.getName().equals(testEntryName)) {
                        final File archive = createTempFile();
                        Files
                            .copy(
                                zip.getInputStream(entry),
                                archive.toPath(),
                                StandardCopyOption.REPLACE_EXISTING);
                        return archive;
                    }
                }
            }
        }
    }

    @Test
    void testLegacyArchiveOpensJUZ() throws IOException {
        final File archive = createTempZipFile("huge-entry-in-small-legacy-good.zip");
        validateZipFileJUZ(archive);
    }

    @Test
    @EnabledOnJre({ JRE.JAVA_8 })
    void testZip64ArchiveFailsLegacyCompatibilityCheckJUZ() throws IOException {
        final File archive = createTempZipFile("huge-entry-in-small-zip64-bad.zip");
        final Boolean isOldJavaUnzip = ZipJavaUtilZip64CompatibilityTest.isOldJuzUnzip0();
        if (Boolean.TRUE.equals(isOldJavaUnzip)) {
            assertThrows(ZipException.class, () -> validateZipFileJUZ(archive));
        } else if (Boolean.FALSE.equals(isOldJavaUnzip)) {
            validateZipFileJUZ(archive);
        }
    }

    @Test
    void testLegacyArchiveOpens() throws IOException {
        final File archive = createTempZipFile("huge-entry-in-small-legacy-good.zip");
        validateWithFakeOldJavaUnzip(archive);
    }

    @Test
    void testZip64ArchiveFailsLegacyCompatibilityCheck() throws IOException {
        final File archive = createTempZipFile("huge-entry-in-small-zip64-bad.zip");
        assertThrows(ZipException.class, () -> validateWithFakeOldJavaUnzip(archive));
    }

    @Test
    void testOrdinaryArchiveWithComment() throws IOException {
        final File archive = createTempFile();
        try (ZipArchiveOutputStream output = openZipArchiveOutputStream(archive)) {
            output.setComment("archive comment");
            output.putArchiveEntry(new ZipArchiveEntry("entry"));
            output.closeArchiveEntry();
        }
        validateWithFakeOldJavaUnzip(archive);
    }

    @Test
    void testEmptyArchive() throws IOException {
        final File archive = createTempFile();
        try (ZipArchiveOutputStream output = openZipArchiveOutputStream(archive)) {
            output.finish();
        }
        validateWithFakeOldJavaUnzip(archive);
    }

    @Test
    void testZip64RequiredForEntryCount() throws IOException {
        final File archive = createTempFile();
        try (ZipArchiveOutputStream output = openZipArchiveOutputStream(archive)) {
            for (int index = 0; index < 0xffff; index++) {
                output.putArchiveEntry(new ZipArchiveEntry("entry" + index));
                output.closeArchiveEntry();
            }
        }
        validateWithFakeOldJavaUnzip(archive);
    }

    @Test
    void testInvalidArchive() throws IOException {
        final File archive = createTempFile();
        assertThrows(IOException.class, () -> validateWithFakeOldJavaUnzip(archive));
    }

    private static ZipArchiveOutputStream openZipArchiveOutputStream(final File archive)
                                                                                         throws IOException {
        final FileOutputStream out = new FileOutputStream(archive);
        ZipArchiveOutputStream res = null;
        try {
            res = new ZipArchiveOutputStream(new BufferedOutputStream(out));
        } finally {
            if (res == null) {
                out.close();
            }
        }
        return res;
    }
}
