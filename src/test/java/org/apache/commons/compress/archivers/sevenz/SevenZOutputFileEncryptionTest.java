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
package org.apache.commons.compress.archivers.sevenz;

import static org.apache.commons.lang3.reflect.FieldUtils.readDeclaredField;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;

import org.apache.commons.compress.AbstractTest;
import org.apache.commons.compress.PasswordRequiredException;
import org.apache.commons.io.output.UnsynchronizedByteArrayOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Tests encryption across independent 7z entry streams and their folder headers.
 */
class SevenZOutputFileEncryptionTest extends AbstractTest {

    private static final char[] PASSWORD = "password".toCharArray();

    /**
     * Checks the serialized folder IVs and packed streams, rather than the writer's cached options.
     */
    private static void assertDistinctStreams(final Path path, final int count) throws Exception {
        final byte[] bytes = Files.readAllBytes(path);
        try (SevenZFile in = SevenZFile.builder().setPath(path).setPassword(PASSWORD).get()) {
            final Archive archive = (Archive) readDeclaredField(in, "archive", true);
            assertEquals(count, archive.folders.length);
            assertEquals(count, archive.packSizes.length);
            final byte[][] ivs = new byte[count][];
            final byte[][] packed = new byte[count][];
            int offset = Math.toIntExact(SevenZFile.SIGNATURE_HEADER_SIZE + archive.packPos);
            for (int i = 0; i < count; i++) {
                ivs[i] = getIv(archive.folders[i]);
                final int end = offset + Math.toIntExact(archive.packSizes[i]);
                packed[i] = Arrays.copyOfRange(bytes, offset, end);
                for (int j = 0; j < i; j++) {
                    assertFalse(Arrays.equals(ivs[j], ivs[i]), "Entries must have different IVs");
                    assertFalse(Arrays.equals(packed[j], packed[i]), "Entries must have different ciphertext");
                    assertFalse(Arrays.equals(Arrays.copyOf(packed[j], 16), Arrays.copyOf(packed[i], 16)), "Leading ciphertext blocks must differ");
                }
                offset = end;
            }
        }
    }

    private static SevenZArchiveEntry entry(final String name) {
        final SevenZArchiveEntry entry = new SevenZArchiveEntry();
        entry.setName(name);
        return entry;
    }

    private static byte[] getIv(final Folder folder) {
        for (final Coder coder : folder.coders) {
            if (Arrays.equals(SevenZMethod.AES256SHA256.getId(), coder.decompressionMethodId)) {
                final byte[] properties = coder.properties;
                final int saltSize = (properties[0] >>> 7 & 1) + (properties[1] >>> 4 & 0xf);
                final int ivSize = (properties[0] >>> 6 & 1) + (properties[1] & 0xf);
                assertEquals(16, ivSize);
                return Arrays.copyOfRange(properties, 2 + saltSize, 2 + saltSize + ivSize);
            }
        }
        throw new AssertionError("Missing AES coder");
    }

    private static byte[] readEntry(final SevenZFile in) throws IOException {
        final UnsynchronizedByteArrayOutputStream result = UnsynchronizedByteArrayOutputStream.builder().get();
        final byte[] buffer = new byte[1024];
        int count;
        while ((count = in.read(buffer)) != -1) {
            result.write(buffer, 0, count);
        }
        return result.toByteArray();
    }

    private static void writeEntry(final SevenZOutputFile out, final SevenZArchiveEntry entry, final byte[] data) throws IOException {
        out.putArchiveEntry(entry);
        out.write(data);
        out.closeArchiveEntry();
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1, 15, 16, 17, 31, 32, 33, 4096})
    void testCopyPaddingAndWriteBoundaries(final int length) throws Exception {
        final Path path = newTempPath("copy-padding.7z");
        final byte[] data = new byte[length];
        for (int i = 0; i < data.length; i++) {
            data[i] = (byte) (31 * i + length);
        }
        try (SevenZOutputFile out = new SevenZOutputFile(path.toFile(), PASSWORD)) {
            out.setContentCompression(SevenZMethod.COPY);
            for (int i = 0; i < 3; i++) {
                out.putArchiveEntry(entry("file-" + i));
                if (i == 0) {
                    for (final byte value : data) {
                        out.write(value);
                    }
                } else if (i == 1) {
                    // Leave a partial block buffered, then exercise the bulk write and trailing padding paths.
                    final int split = Math.min(length, 7);
                    out.write(data, 0, split);
                    out.write(data, split, length - split);
                } else {
                    out.write(new ByteArrayInputStream(data));
                }
                out.closeArchiveEntry();
            }
        }
        assertDistinctStreams(path, length == 0 ? 0 : 3);
        try (SevenZFile in = SevenZFile.builder().setPath(path).setPassword(PASSWORD).get()) {
            for (int i = 0; i < 3; i++) {
                assertEquals("file-" + i, in.getNextEntry().getName());
                assertArrayEquals(data, readEntry(in));
            }
            assertNull(in.getNextEntry());
        }
    }

    @Test
    void testEmptyArchive() throws Exception {
        final Path path = newTempPath("empty.7z");
        try (SevenZOutputFile out = new SevenZOutputFile(path.toFile(), PASSWORD)) {
            out.finish();
        }
        assertDistinctStreams(path, 0);
        try (SevenZFile in = SevenZFile.builder().setPath(path).get()) {
            assertNull(in.getNextEntry());
        }
    }

    @Test
    void testEqualEntryObjects() throws Exception {
        final Path path = newTempPath("equal.7z");
        final byte[] data = new byte[32];
        try (SevenZOutputFile out = new SevenZOutputFile(path.toFile(), PASSWORD)) {
            out.setContentCompression(SevenZMethod.COPY);
            final SevenZArchiveEntry first = entry("duplicate");
            writeEntry(out, first, data);
            // Distinct entries can compare equal when their metadata is already populated.
            final SevenZArchiveEntry second = entry("duplicate");
            second.setHasStream(first.hasStream());
            second.setHasCrc(first.getHasCrc());
            second.setSize(first.getSize());
            second.setCompressedSize(first.getCompressedSize());
            second.setCrcValue(first.getCrcValue());
            second.setCompressedCrcValue(first.getCompressedCrcValue());
            assertNotSame(first, second);
            assertEquals(first, second);
            writeEntry(out, second, data);
        }
        assertDistinctStreams(path, 2);
        try (SevenZFile in = SevenZFile.builder().setPath(path).setPassword(PASSWORD).get()) {
            for (int i = 0; i < 2; i++) {
                assertEquals("duplicate", in.getNextEntry().getName());
                assertArrayEquals(data, readEntry(in));
            }
            assertNull(in.getNextEntry());
        }
    }

    @ParameterizedTest
    @EnumSource(value = SevenZMethod.class, names = {"COPY", "LZMA", "LZMA2", "DEFLATE", "BZIP2"})
    void testIdenticalEntries(final SevenZMethod method) throws Exception {
        final Path path = newTempPath("identical.7z");
        final byte[] data = new byte[33];
        Arrays.fill(data, (byte) 42);
        try (SevenZOutputFile out = new SevenZOutputFile(path.toFile(), PASSWORD)) {
            out.setContentCompression(method);
            for (int i = 0; i < 3; i++) {
                writeEntry(out, entry("duplicate"), data);
            }
        }
        assertDistinctStreams(path, 3);
        try (SevenZFile in = SevenZFile.builder().setPath(path).setPassword(PASSWORD).get()) {
            for (int i = 0; i < 3; i++) {
                assertEquals("duplicate", in.getNextEntry().getName());
                assertArrayEquals(data, readEntry(in));
            }
            assertNull(in.getNextEntry());
        }
    }

    @Test
    void testMissingAndWrongPassword() throws IOException {
        final Path path = newTempPath("password.7z");
        try (SevenZOutputFile out = new SevenZOutputFile(path.toFile(), PASSWORD)) {
            out.setContentCompression(SevenZMethod.COPY);
            writeEntry(out, entry("file"), new byte[33]);
        }
        try (SevenZFile in = SevenZFile.builder().setPath(path).get()) {
            assertThrows(PasswordRequiredException.class, () -> {
                in.getNextEntry();
                readEntry(in);
            });
        }
        try (SevenZFile in = SevenZFile.builder().setPath(path).setPassword("wrong").get()) {
            assertThrows(IOException.class, () -> {
                in.getNextEntry();
                readEntry(in);
            });
        }
    }

    @Test
    void testMixedEntriesAndWriteMethods() throws Exception {
        final Path path = newTempPath("mixed.7z");
        final int[] lengths = {0, 1, 15, 16, 17, 0, 31, 32, 33, 4096};
        try (SevenZOutputFile out = new SevenZOutputFile(path.toFile(), PASSWORD)) {
            out.setContentCompression(SevenZMethod.DEFLATE);
            final SevenZArchiveEntry directory = entry("directory/");
            directory.setDirectory(true);
            writeEntry(out, directory, new byte[0]);
            for (final int length : lengths) {
                final SevenZArchiveEntry entry = entry("file-" + length);
                if (length % 2 == 0) {
                    entry.setContentMethods(Collections.singletonList(new SevenZMethodConfiguration(SevenZMethod.COPY)));
                }
                final byte[] data = new byte[length];
                Arrays.fill(data, (byte) length);
                out.putArchiveEntry(entry);
                if (length % 3 == 0) {
                    for (final byte value : data) {
                        out.write(value);
                    }
                } else if (length % 3 == 1) {
                    final int split = length / 2;
                    out.write(data, 0, split);
                    out.write(data, split, length - split);
                } else {
                    out.write(new ByteArrayInputStream(data));
                }
                out.closeArchiveEntry();
            }
        }
        assertDistinctStreams(path, 8);
        try (SevenZFile in = SevenZFile.builder().setPath(path).setPassword(PASSWORD).get()) {
            assertTrue(in.getNextEntry().isDirectory());
            for (final int length : lengths) {
                assertEquals("file-" + length, in.getNextEntry().getName());
                final byte[] expected = new byte[length];
                Arrays.fill(expected, (byte) length);
                assertArrayEquals(expected, readEntry(in));
            }
            assertNull(in.getNextEntry());
        }
    }

    @Test
    void testOnlyEmptyEntries() throws Exception {
        final Path path = newTempPath("only-empty.7z");
        try (SevenZOutputFile out = new SevenZOutputFile(path.toFile(), PASSWORD)) {
            final SevenZArchiveEntry directory = entry("directory/");
            directory.setDirectory(true);
            writeEntry(out, directory, new byte[0]);
            writeEntry(out, entry("empty"), new byte[0]);
        }
        assertDistinctStreams(path, 0);
        try (SevenZFile in = SevenZFile.builder().setPath(path).get()) {
            assertTrue(in.getNextEntry().isDirectory());
            final SevenZArchiveEntry entry = in.getNextEntry();
            assertEquals("empty", entry.getName());
            assertFalse(entry.hasStream());
            assertArrayEquals(new byte[0], readEntry(in));
            assertNull(in.getNextEntry());
        }
    }

    @ParameterizedTest
    @CsvSource({"COPY,false", "COPY,true", "LZMA2,false", "LZMA2,true"})
    void testRenamingEntry(final SevenZMethod method, final boolean afterClose) throws Exception {
        final Path path = newTempPath("renamed.7z");
        final byte[] data = new byte[33];
        try (SevenZOutputFile out = new SevenZOutputFile(path.toFile(), PASSWORD)) {
            out.setContentCompression(method);
            final SevenZArchiveEntry entry = entry("original");
            out.putArchiveEntry(entry);
            out.write(data);
            if (afterClose) {
                out.closeArchiveEntry();
            }
            entry.setName("renamed");
            if (!afterClose) {
                out.closeArchiveEntry();
            }
            writeEntry(out, entry("second"), data);
        }
        assertDistinctStreams(path, 2);
        try (SevenZFile in = SevenZFile.builder().setPath(path).setPassword(PASSWORD).get()) {
            assertEquals("renamed", in.getNextEntry().getName());
            assertArrayEquals(data, readEntry(in));
            assertEquals("second", in.getNextEntry().getName());
            assertArrayEquals(data, readEntry(in));
            assertNull(in.getNextEntry());
        }
    }

    @Test
    void testRenamingUnencryptedEntryWithMultipleCoders() throws IOException {
        final Path path = newTempPath("unencrypted.7z");
        final byte[] data = new byte[33];
        try (SevenZOutputFile out = new SevenZOutputFile(path.toFile())) {
            out.setContentMethods(Arrays.asList(new SevenZMethodConfiguration(SevenZMethod.COPY), new SevenZMethodConfiguration(SevenZMethod.LZMA2)));
            final SevenZArchiveEntry entry = entry("original");
            writeEntry(out, entry, data);
            entry.setName("renamed");
        }
        try (SevenZFile in = SevenZFile.builder().setPath(path).get()) {
            assertEquals("renamed", in.getNextEntry().getName());
            assertArrayEquals(data, readEntry(in));
            assertNull(in.getNextEntry());
        }
    }

    @Test
    void testSharedPrefixes() throws Exception {
        final Path path = newTempPath("prefixes.7z");
        try (SevenZOutputFile out = new SevenZOutputFile(path.toFile(), PASSWORD)) {
            out.setContentCompression(SevenZMethod.COPY);
            for (int i = 0; i < 2; i++) {
                final byte[] data = new byte[32];
                data[16] = (byte) i;
                writeEntry(out, entry("file-" + i), data);
            }
        }
        assertDistinctStreams(path, 2);
        try (SevenZFile in = SevenZFile.builder().setPath(path).setPassword(PASSWORD).get()) {
            for (int i = 0; i < 2; i++) {
                assertEquals("file-" + i, in.getNextEntry().getName());
                final byte[] expected = new byte[32];
                expected[16] = (byte) i;
                assertArrayEquals(expected, readEntry(in));
            }
            assertNull(in.getNextEntry());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "password", "p\u00e4ss\uD83D\uDD11"})
    void testSingleEntry(final String password) throws IOException {
        final Path path = newTempPath("single.7z");
        final byte[] data = new byte[17];
        try (SevenZOutputFile out = new SevenZOutputFile(path.toFile(), password.toCharArray())) {
            writeEntry(out, entry("file"), data);
        }
        try (SevenZFile in = SevenZFile.builder().setPath(path).setPassword(password).get()) {
            assertNotNull(in.getNextEntry());
            assertArrayEquals(data, readEntry(in));
            assertNull(in.getNextEntry());
        }
    }
}
