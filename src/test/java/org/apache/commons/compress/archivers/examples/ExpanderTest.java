/*
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements.  See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership.  The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License.  You may obtain a copy of the License at
 *
 *   https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied.  See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */
package org.apache.commons.compress.archivers.examples;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.channels.FileChannel;
import java.nio.channels.SeekableByteChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

import org.apache.commons.compress.AbstractTest;
import org.apache.commons.compress.archivers.ArchiveEntry;
import org.apache.commons.compress.archivers.ArchiveException;
import org.apache.commons.compress.archivers.ArchiveOutputStream;
import org.apache.commons.compress.archivers.ArchiveStreamFactory;
import org.apache.commons.compress.archivers.StreamingNotSupportedException;
import org.apache.commons.compress.archivers.sevenz.SevenZFile;
import org.apache.commons.compress.archivers.sevenz.SevenZOutputFile;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.apache.commons.compress.archivers.tar.TarFile;
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry;
import org.apache.commons.compress.archivers.zip.ZipArchiveInputStream;
import org.apache.commons.compress.archivers.zip.ZipFile;
import org.apache.commons.io.IOUtils;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ExpanderTest extends AbstractTest {

    private File archive;

    private void assertHelloWorld(final String fileName, final String suffix) throws IOException {
        assertTrue(new File(tempResultDir, fileName).isFile(), fileName + " does not exist");
        final byte[] expected = ("Hello, world " + suffix).getBytes(UTF_8);
        final byte[] actual = Files.readAllBytes(tempResultDir.toPath().resolve(fileName));
        assertArrayEquals(expected, actual);
    }

    /**
     * Checks the contents selected by an exact ZIP entry name.
     *
     * @param zip      the archive to read.
     * @param name     the entry name.
     * @param expected the expected contents.
     * @throws IOException if the entry cannot be read.
     */
    private void assertZipEntryContents(final ZipFile zip, final String name, final String expected) throws IOException {
        final ZipArchiveEntry entry = zip.getEntry(name);
        assertNotNull(entry, name);
        try (InputStream in = zip.getInputStream(entry)) {
            assertArrayEquals(expected.getBytes(UTF_8), IOUtils.toByteArray(in));
        }
    }

    /**
     * Expands the fixture through the requested ZIP reader.
     *
     * @param zip       the seekable archive reader.
     * @param streaming whether to use a separate streaming reader.
     * @throws IOException if extraction fails.
     */
    private void expandZip(final ZipFile zip, final boolean streaming) throws IOException {
        if (streaming) {
            try (InputStream in = Files.newInputStream(archive.toPath()); ZipArchiveInputStream stream = new ZipArchiveInputStream(in)) {
                new Expander().expand(stream, tempResultDir);
            }
        } else {
            new Expander().expand(zip, tempResultDir);
        }
    }

    private void setup7z() throws IOException {
        archive = newTempFile("test.7z");
        final File dummy = newTempFile("x");
        try (OutputStream o = Files.newOutputStream(dummy.toPath())) {
            o.write(new byte[14]);
        }
        try (SevenZOutputFile aos = new SevenZOutputFile(archive)) {
            aos.putArchiveEntry(aos.createArchiveEntry(getTempDirFile(), "a"));
            aos.closeArchiveEntry();
            aos.putArchiveEntry(aos.createArchiveEntry(getTempDirFile(), "a/b"));
            aos.closeArchiveEntry();
            aos.putArchiveEntry(aos.createArchiveEntry(getTempDirFile(), "a/b/c"));
            aos.closeArchiveEntry();
            aos.putArchiveEntry(aos.createArchiveEntry(dummy, "a/b/d.txt"));
            aos.write("Hello, world 1".getBytes(UTF_8));
            aos.closeArchiveEntry();
            aos.putArchiveEntry(aos.createArchiveEntry(dummy, "a/b/c/e.txt"));
            aos.write("Hello, world 2".getBytes(UTF_8));
            aos.closeArchiveEntry();
            aos.finish();
        }
    }

    /**
     * Creates two entries that share an output path, followed by an unrelated entry.
     *
     * @param format    the archive format.
     * @param firstName the first entry's name.
     * @throws IOException if the archive cannot be written.
     */
    private void setupArchiveWithCollidingEntries(final String format, final String firstName) throws IOException {
        archive = newTempFile("collisions." + format);
        final Path contentFile = newTempFile("entry-content").toPath();
        final String[] names = {firstName, "policy.json", "after.txt"};
        final String[] contents = {"Original policy with longer content", "Updated policy", "After policy"};
        try (OutputStream out = Files.newOutputStream(archive.toPath());
                ArchiveOutputStream<ArchiveEntry> aos = ArchiveStreamFactory.DEFAULT.createArchiveOutputStream(format, out)) {
            for (int i = 0; i < names.length; i++) {
                final byte[] data = contents[i].getBytes(UTF_8);
                Files.write(contentFile, data);
                aos.putArchiveEntry(aos.createArchiveEntry(contentFile, names[i]));
                aos.write(data);
                aos.closeArchiveEntry();
            }
        }
    }

    private void setupTar() throws IOException, ArchiveException {
        archive = newTempFile("test.tar");
        final File dummy = newTempFile("x");
        try (OutputStream o = Files.newOutputStream(dummy.toPath())) {
            o.write(new byte[14]);
        }
        try (@SuppressWarnings("resource") // Files.newOutputStream result closed by ArchiveOutputStream
        ArchiveOutputStream<ArchiveEntry> aos = ArchiveStreamFactory.DEFAULT.createArchiveOutputStream("tar", Files.newOutputStream(archive.toPath()))) {
            aos.putArchiveEntry(aos.createArchiveEntry(getTempDirFile(), "a"));
            aos.closeArchiveEntry();
            aos.putArchiveEntry(aos.createArchiveEntry(getTempDirFile(), "a/b"));
            aos.closeArchiveEntry();
            aos.putArchiveEntry(aos.createArchiveEntry(getTempDirFile(), "a/b/c"));
            aos.closeArchiveEntry();
            aos.putArchiveEntry(aos.createArchiveEntry(dummy, "a/b/d.txt"));
            aos.writeUtf8("Hello, world 1");
            aos.closeArchiveEntry();
            aos.putArchiveEntry(aos.createArchiveEntry(dummy, "a/b/c/e.txt"));
            aos.writeUtf8("Hello, world 2");
            aos.closeArchiveEntry();
            aos.finish();
        }
    }

    private void setupTarForCompress603() throws IOException, ArchiveException {
        archive = newTempFile("test.tar");
        final File dummy = newTempFile("x");
        try (OutputStream o = Files.newOutputStream(dummy.toPath())) {
            o.write(new byte[14]);
        }
        try (@SuppressWarnings("resource") // Files.newOutputStream result closed by ArchiveOutputStream
        ArchiveOutputStream<ArchiveEntry> aos = ArchiveStreamFactory.DEFAULT.createArchiveOutputStream("tar", Files.newOutputStream(archive.toPath()))) {
            aos.putArchiveEntry(aos.createArchiveEntry(getTempDirFile(), "./"));
            aos.closeArchiveEntry();
            aos.putArchiveEntry(aos.createArchiveEntry(getTempDirFile(), "./a"));
            aos.closeArchiveEntry();
            aos.putArchiveEntry(aos.createArchiveEntry(getTempDirFile(), "./a/b"));
            aos.closeArchiveEntry();
            aos.putArchiveEntry(aos.createArchiveEntry(getTempDirFile(), "./a/b/c"));
            aos.closeArchiveEntry();
            aos.putArchiveEntry(aos.createArchiveEntry(dummy, "./a/b/d.txt"));
            aos.writeUtf8("Hello, world 1");
            aos.closeArchiveEntry();
            aos.putArchiveEntry(aos.createArchiveEntry(dummy, "./a/b/c/e.txt"));
            aos.writeUtf8("Hello, world 2");
            aos.closeArchiveEntry();
            aos.finish();
        }
    }

    private void setupZip() throws IOException, ArchiveException {
        archive = newTempFile("test.zip");
        final File dummy = newTempFile("x");
        try (OutputStream o = Files.newOutputStream(dummy.toPath())) {
            o.write(new byte[14]);
        }
        try (@SuppressWarnings("resource") // // Files.newOutputStream result closed by ArchiveOutputStream
        ArchiveOutputStream<ArchiveEntry> aos = ArchiveStreamFactory.DEFAULT.createArchiveOutputStream("zip", Files.newOutputStream(archive.toPath()))) {
            aos.putArchiveEntry(aos.createArchiveEntry(getTempDirFile(), "a"));
            aos.closeArchiveEntry();
            aos.putArchiveEntry(aos.createArchiveEntry(getTempDirFile(), "a/b"));
            aos.closeArchiveEntry();
            aos.putArchiveEntry(aos.createArchiveEntry(getTempDirFile(), "a/b/c"));
            aos.closeArchiveEntry();
            aos.putArchiveEntry(aos.createArchiveEntry(dummy, "a/b/d.txt"));
            aos.writeUtf8("Hello, world 1");
            aos.closeArchiveEntry();
            aos.putArchiveEntry(aos.createArchiveEntry(dummy, "a/b/c/e.txt"));
            aos.writeUtf8("Hello, world 2");
            aos.closeArchiveEntry();
            aos.finish();
        }
    }

    private void setupZip(final String entry) throws IOException, ArchiveException {
        archive = newTempFile("test.zip");
        final File dummy = newTempFile("x");
        try (OutputStream o = Files.newOutputStream(dummy.toPath())) {
            o.write(new byte[14]);
        }
        try (@SuppressWarnings("resource") // Files.newOutputStream result closed by ArchiveOutputStream
        ArchiveOutputStream<ArchiveEntry> aos = ArchiveStreamFactory.DEFAULT.createArchiveOutputStream("zip", Files.newOutputStream(archive.toPath()))) {
            aos.putArchiveEntry(aos.createArchiveEntry(dummy, entry));
            aos.writeUtf8("Hello, world 1");
            aos.closeArchiveEntry();
            aos.finish();
        }
    }

    @Test
    void testCompress603Tar() throws IOException, ArchiveException {
        setupTarForCompress603();
        try (TarFile f = TarFile.builder().setFile(archive).get()) {
            new Expander().expand(f, tempResultDir);
        }
        verifyTargetDir();
    }

    @Test
    void testFileCantEscapeDoubleDotPath() throws IOException, ArchiveException {
        setupZip("../foo");
        try (ZipFile f = ZipFile.builder().setFile(archive).get()) {
            assertThrows(ArchiveException.class, () -> new Expander().expand(f, tempResultDir));
        }
    }

    @Test
    void testFileCantEscapeDoubleDotPathWithSimilarSibling() throws IOException, ArchiveException {
        final String sibling = tempResultDir.getName() + "x";
        final File s = new File(tempResultDir.getParentFile(), sibling);
        assumeFalse(s.exists());
        s.mkdirs();
        assumeTrue(s.exists());
        setupZip("../" + sibling + "/a");
        try (ZipFile f = ZipFile.builder().setFile(archive).get()) {
            assertThrows(ArchiveException.class, () -> new Expander().expand(f, tempResultDir));
        }
    }

    @Test
    void testFileCantEscapeViaAbsolutePath() throws IOException, ArchiveException {
        setupZip("/tmp/foo");
        try (ZipFile f = ZipFile.builder().setFile(archive).get()) {
            assertThrows(ArchiveException.class, () -> new Expander().expand(f, tempResultDir));
        }
        assertFalse(new File(tempResultDir, "tmp/foo").isFile());
    }

    @Test
    void testSevenZChannelVersion() throws IOException, ArchiveException {
        setup7z();
        try (SeekableByteChannel c = FileChannel.open(archive.toPath(), StandardOpenOption.READ)) {
            new Expander().expand("7z", c, tempResultDir);
        }
        verifyTargetDir();
    }

    @Test
    void testSevenZFileVersion() throws IOException {
        setup7z();
        try (SevenZFile file = SevenZFile.builder().setFile(archive).get()) {
            new Expander().expand(file, tempResultDir);
        }
        verifyTargetDir();
    }

    @Test
    void testSevenZInputStreamVersion() throws IOException {
        setup7z();
        try (InputStream i = new BufferedInputStream(Files.newInputStream(archive.toPath()))) {
            assertThrows(StreamingNotSupportedException.class, () -> new Expander().expand("7z", i, tempResultDir));
        }
    }

    @Test
    void testSevenZInputStreamVersionWithAutoDetection() throws IOException {
        setup7z();
        try (InputStream i = new BufferedInputStream(Files.newInputStream(archive.toPath()))) {
            assertThrows(StreamingNotSupportedException.class, () -> new Expander().expand(i, tempResultDir));
        }
    }

    @Test
    void testSevenZTwoFileVersion() throws IOException, ArchiveException {
        setup7z();
        new Expander().expand("7z", archive, tempResultDir);
        verifyTargetDir();
    }

    @Test
    void testSevenZTwoFileVersionWithAutoDetection() throws IOException, ArchiveException {
        setup7z();
        new Expander().expand(archive, tempResultDir);
        verifyTargetDir();
    }

    @ParameterizedTest(name = "streaming={0}")
    @ValueSource(booleans = {false, true})
    void testTarDuplicateEntries(final boolean streaming) throws IOException {
        setupArchiveWithCollidingEntries("tar", "policy.json");
        if (streaming) {
            try (InputStream in = Files.newInputStream(archive.toPath()); TarArchiveInputStream stream = new TarArchiveInputStream(in)) {
                new Expander().expand(stream, tempResultDir);
            }
        } else {
            try (TarFile tar = TarFile.builder().setFile(archive).get()) {
                new Expander().expand(tar, tempResultDir);
            }
        }
        assertArrayEquals("Updated policy".getBytes(UTF_8), Files.readAllBytes(tempResultDir.toPath().resolve("policy.json")));
        assertArrayEquals("After policy".getBytes(UTF_8), Files.readAllBytes(tempResultDir.toPath().resolve("after.txt")));
    }

    @Test
    void testTarFileVersion() throws IOException, ArchiveException {
        setupTar();
        try (TarFile f = TarFile.builder().setFile(archive).get()) {
            new Expander().expand(f, tempResultDir);
        }
        verifyTargetDir();
    }

    @ParameterizedTest(name = "streaming={0}")
    @ValueSource(booleans = {false, true})
    void testZipDuplicateEntries(final boolean streaming) throws IOException {
        setupArchiveWithCollidingEntries("zip", "policy.json");
        try (ZipFile zip = ZipFile.builder().setFile(archive).get()) {
            assertZipEntryContents(zip, "policy.json", "Original policy with longer content");
            expandZip(zip, streaming);
        }
        assertArrayEquals("Updated policy".getBytes(UTF_8), Files.readAllBytes(tempResultDir.toPath().resolve("policy.json")));
        assertArrayEquals("After policy".getBytes(UTF_8), Files.readAllBytes(tempResultDir.toPath().resolve("after.txt")));
    }

    @Test
    void testZipFileVersion() throws IOException, ArchiveException {
        setupZip();
        try (ZipFile f = ZipFile.builder().setFile(archive).get()) {
            new Expander().expand(f, tempResultDir);
        }
        verifyTargetDir();
    }

    @ParameterizedTest(name = "streaming={0}")
    @ValueSource(booleans = {false, true})
    void testZipNormalizedEntryNames(final boolean streaming) throws IOException {
        setupArchiveWithCollidingEntries("zip", "./policy.json");
        try (ZipFile zip = ZipFile.builder().setFile(archive).get()) {
            assertZipEntryContents(zip, "./policy.json", "Original policy with longer content");
            assertZipEntryContents(zip, "policy.json", "Updated policy");
            expandZip(zip, streaming);
        }
        assertArrayEquals("Updated policy".getBytes(UTF_8), Files.readAllBytes(tempResultDir.toPath().resolve("policy.json")));
        assertArrayEquals("After policy".getBytes(UTF_8), Files.readAllBytes(tempResultDir.toPath().resolve("after.txt")));
    }

    private void verifyTargetDir() throws IOException {
        assertTrue(new File(tempResultDir, "a").isDirectory(), "a has not been created");
        assertTrue(new File(tempResultDir, "a/b").isDirectory(), "a/b has not been created");
        assertTrue(new File(tempResultDir, "a/b/c").isDirectory(), "a/b/c has not been created");
        assertHelloWorld("a/b/d.txt", "1");
        assertHelloWorld("a/b/c/e.txt", "2");
    }

}
