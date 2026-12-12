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

package org.apache.commons.compress.archivers.zip;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.channels.ClosedChannelException;
import java.nio.channels.NonWritableChannelException;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;
import java.util.zip.ZipInputStream;

import org.apache.commons.compress.utils.SeekableInMemoryByteChannel;
import org.apache.commons.io.IOUtils;
import org.apache.commons.io.function.IOSupplier;
import org.apache.commons.io.output.NullOutputStream;
import org.apache.commons.lang3.SystemUtils;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * Tests {@link StoredZipArchive}.
 */
class StoredZipArchiveTest {

    /**
     * Exposes an archive as a read-only channel by writing the requested range on each read.
     */
    private static final class ArchiveChannel implements SeekableByteChannel {

        private final StoredZipArchive archive;
        private long position;
        private boolean open = true;

        ArchiveChannel(final StoredZipArchive archive) {
            this.archive = archive;
        }

        @Override
        public void close() {
            open = false;
        }

        @Override
        public boolean isOpen() {
            return open;
        }

        @Override
        public long position() {
            return position;
        }

        @Override
        public SeekableByteChannel position(final long newPosition) {
            position = newPosition;
            return this;
        }

        @Override
        public int read(final ByteBuffer dst) throws IOException {
            if (!open) {
                throw new ClosedChannelException();
            }
            if (position >= archive.getSize()) {
                return -1;
            }
            final int length = (int) Math.min(dst.remaining(), archive.getSize() - position);
            final ByteArrayOutputStream out = new ByteArrayOutputStream(length);
            archive.writeTo(out, position, length);
            dst.put(out.toByteArray());
            position += length;
            return length;
        }

        @Override
        public long size() {
            return archive.getSize();
        }

        @Override
        public SeekableByteChannel truncate(final long size) {
            throw new NonWritableChannelException();
        }

        @Override
        public int write(final ByteBuffer src) {
            throw new NonWritableChannelException();
        }
    }

    /**
     * A channel of the given size that contains only zero bytes.
     */
    private static final class ZeroChannel implements SeekableByteChannel {

        private final long size;
        private long position;
        private boolean open = true;

        ZeroChannel(final long size) {
            this.size = size;
        }

        @Override
        public void close() {
            open = false;
        }

        @Override
        public boolean isOpen() {
            return open;
        }

        @Override
        public long position() {
            return position;
        }

        @Override
        public SeekableByteChannel position(final long newPosition) {
            position = newPosition;
            return this;
        }

        @Override
        public int read(final ByteBuffer dst) {
            if (position >= size) {
                return -1;
            }
            final int length = (int) Math.min(dst.remaining(), size - position);
            for (int i = 0; i < length; i++) {
                dst.put((byte) 0);
            }
            position += length;
            return length;
        }

        @Override
        public long size() {
            return size;
        }

        @Override
        public SeekableByteChannel truncate(final long size) {
            throw new NonWritableChannelException();
        }

        @Override
        public int write(final ByteBuffer src) {
            throw new NonWritableChannelException();
        }
    }

    private static final long TIME = 1_700_000_000_000L;

    private static StoredZipArchive.Builder addAll(final StoredZipArchive.Builder builder, final Map<String, byte[]> contents) {
        contents.forEach((name, data) -> builder.addEntry(name, data.length, crc(data), TIME, content(data)));
        return builder;
    }

    private static IOSupplier<SeekableByteChannel> content(final byte[] data) {
        return () -> new SeekableInMemoryByteChannel(data);
    }

    private static long crc(final byte[] data) {
        final CRC32 crc = new CRC32();
        crc.update(data);
        return crc.getValue();
    }

    private static long crcOfZeros(final long size) {
        final CRC32 crc = new CRC32();
        final byte[] zeros = new byte[1 << 20];
        long remaining = size;
        while (remaining > 0) {
            final int length = (int) Math.min(zeros.length, remaining);
            crc.update(zeros, 0, length);
            remaining -= length;
        }
        return crc.getValue();
    }

    private static Map<String, byte[]> sampleContents() {
        final Random random = new Random(42);
        final Map<String, byte[]> contents = new LinkedHashMap<>();
        contents.put("a.txt", "Hello, World!".getBytes(StandardCharsets.UTF_8));
        contents.put("empty.txt", new byte[0]);
        final byte[] binary = new byte[70_000];
        random.nextBytes(binary);
        contents.put("dir/büñ.bin", binary);
        final byte[] small = new byte[300];
        random.nextBytes(small);
        contents.put("c.bin", small);
        return contents;
    }

    private static byte[] toByteArray(final StoredZipArchive archive) throws IOException {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        archive.writeTo(out);
        return out.toByteArray();
    }

    private static byte[] toByteArray(final StoredZipArchive archive, final long offset, final long length) throws IOException {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        archive.writeTo(out, offset, length);
        return out.toByteArray();
    }

    private static void assertReadableByCommons(final byte[] zip, final Map<String, byte[]> contents) throws IOException {
        try (ZipFile zipFile = ZipFile.builder().setSeekableByteChannel(new SeekableInMemoryByteChannel(zip)).get()) {
            final List<String> names = new ArrayList<>();
            final Enumeration<ZipArchiveEntry> entries = zipFile.getEntriesInPhysicalOrder();
            while (entries.hasMoreElements()) {
                final ZipArchiveEntry entry = entries.nextElement();
                names.add(entry.getName());
                assertEquals(ZipMethod.STORED.getCode(), entry.getMethod());
                assertEquals(crc(contents.get(entry.getName())), entry.getCrc());
                try (InputStream in = zipFile.getInputStream(entry)) {
                    assertArrayEquals(contents.get(entry.getName()), IOUtils.toByteArray(in), entry.getName());
                }
            }
            assertEquals(new ArrayList<>(contents.keySet()), names);
        }
    }

    private static void assertReadableByJdk(final byte[] zip, final Map<String, byte[]> contents, final Path tempDir, final boolean checkJdkZipFile)
            throws IOException {
        final List<String> names = new ArrayList<>();
        try (ZipInputStream in = new ZipInputStream(new ByteArrayInputStream(zip), StandardCharsets.UTF_8)) {
            ZipEntry entry;
            while ((entry = in.getNextEntry()) != null) {
                names.add(entry.getName());
                assertArrayEquals(contents.get(entry.getName()), IOUtils.toByteArray(in), entry.getName());
            }
        }
        assertEquals(new ArrayList<>(contents.keySet()), names);
        if (!checkJdkZipFile) {
            return;
        }
        final Path file = tempDir.resolve("jdk.zip");
        Files.write(file, zip);
        try (java.util.zip.ZipFile zipFile = new java.util.zip.ZipFile(file.toFile(), StandardCharsets.UTF_8)) {
            assertEquals(contents.size(), zipFile.size());
            for (final Map.Entry<String, byte[]> expected : contents.entrySet()) {
                final ZipEntry entry = zipFile.getEntry(expected.getKey());
                assertEquals(expected.getValue().length, entry.getSize());
                try (InputStream in = zipFile.getInputStream(entry)) {
                    assertArrayEquals(expected.getValue(), IOUtils.toByteArray(in), expected.getKey());
                }
            }
        }
    }

    @TempDir
    Path tempDir;

    @Test
    void testAddEntryFromPath() throws IOException {
        final byte[] data = "file content".getBytes(StandardCharsets.UTF_8);
        final Path file = tempDir.resolve("source.txt");
        Files.write(file, data);
        final StoredZipArchive archive = StoredZipArchive.builder().addEntry("source.txt", file, crc(data)).get();
        final Map<String, byte[]> contents = new LinkedHashMap<>();
        contents.put("source.txt", data);
        assertReadableByCommons(toByteArray(archive), contents);
    }

    @Test
    void testBuilderReuseDoesNotChangeExistingArchive() throws IOException {
        final Map<String, byte[]> contents = sampleContents();
        final StoredZipArchive.Builder builder = addAll(StoredZipArchive.builder(), contents);
        final StoredZipArchive first = builder.get();
        final byte[] expected = toByteArray(first);
        final StoredZipArchive second = builder.setZip64Mode(Zip64Mode.Always).get();
        assertTrue(second.getSize() > first.getSize());
        assertArrayEquals(expected, toByteArray(first));
        assertReadableByCommons(toByteArray(second), contents);
    }

    @Test
    void testCrcMismatchIsDetectedOnCompleteEntry() throws IOException {
        final byte[] data = "some data".getBytes(StandardCharsets.UTF_8);
        final StoredZipArchive archive = StoredZipArchive.builder().addEntry("x", data.length, crc(data) ^ 1, TIME, content(data)).get();
        assertThrows(ZipException.class, () -> archive.writeTo(NullOutputStream.INSTANCE));
        // a range that covers only part of the entry data can't be verified
        archive.writeTo(NullOutputStream.INSTANCE, 0, 31 + 2);
    }

    @Test
    void testEmptyArchive() throws IOException {
        final StoredZipArchive archive = StoredZipArchive.builder().get();
        assertEquals(0, archive.getEntryCount());
        assertEquals(22, archive.getSize());
        try (ZipFile zipFile = ZipFile.builder().setSeekableByteChannel(new SeekableInMemoryByteChannel(toByteArray(archive))).get()) {
            assertFalse(zipFile.getEntries().hasMoreElements());
        }
    }

    @Test
    void testEveryByteMatchesCompleteArchive() throws IOException {
        final Map<String, byte[]> contents = new LinkedHashMap<>();
        contents.put("one", new byte[] { 1, 2, 3 });
        contents.put("two", new byte[0]);
        contents.put("three", new byte[] { 4 });
        final StoredZipArchive archive = addAll(StoredZipArchive.builder().setZip64Mode(Zip64Mode.Always), contents).get();
        final byte[] full = toByteArray(archive);
        for (int offset = 0; offset < full.length; offset++) {
            for (int length = 0; length <= full.length - offset; length++) {
                assertArrayEquals(Arrays.copyOfRange(full, offset, offset + length), toByteArray(archive, offset, length), offset + "+" + length);
            }
        }
    }

    @Test
    void testInvalidArguments() {
        final StoredZipArchive.Builder builder = StoredZipArchive.builder();
        final IOSupplier<SeekableByteChannel> content = content(new byte[0]);
        final char[] longName = new char[65536];
        Arrays.fill(longName, 'a');
        assertThrows(IllegalArgumentException.class, () -> builder.addEntry(new String(longName), 0, 0, TIME, content));
        assertThrows(IllegalArgumentException.class, () -> builder.addEntry("x", -1, 0, TIME, content));
        assertThrows(IllegalArgumentException.class, () -> builder.addEntry("x", 0, -1, TIME, content));
        assertThrows(IllegalArgumentException.class, () -> builder.addEntry("x", 0, 0x1_0000_0000L, TIME, content));
        assertThrows(NullPointerException.class, () -> builder.addEntry(null, 0, 0, TIME, content));
        assertThrows(NullPointerException.class, () -> builder.addEntry("x", 0, 0, TIME, null));
        assertThrows(IllegalArgumentException.class, () -> builder.setBufferSize(0));
        // 65535 bytes is the longest allowed name
        builder.addEntry(new String(longName, 0, 65535), 0, 0, TIME, content);
    }

    @Test
    void testInvalidRange() throws IOException {
        final StoredZipArchive archive = addAll(StoredZipArchive.builder(), sampleContents()).get();
        final long size = archive.getSize();
        final OutputStream out = NullOutputStream.INSTANCE;
        assertThrows(IndexOutOfBoundsException.class, () -> archive.writeTo(out, -1, 1));
        assertThrows(IndexOutOfBoundsException.class, () -> archive.writeTo(out, 0, -1));
        assertThrows(IndexOutOfBoundsException.class, () -> archive.writeTo(out, 0, size + 1));
        assertThrows(IndexOutOfBoundsException.class, () -> archive.writeTo(out, size, 1));
        assertThrows(IndexOutOfBoundsException.class, () -> archive.writeTo(out, Long.MAX_VALUE, Long.MAX_VALUE));
        archive.writeTo(out, size, 0);
    }

    @Test
    void testLargeEntryUsesZip64() throws IOException {
        final long bigSize = 0x1_0000_0000L + 10;
        final long bigCrc = crcOfZeros(bigSize);
        final byte[] small = "after the big entry".getBytes(StandardCharsets.UTF_8);
        final StoredZipArchive archive = StoredZipArchive.builder()
                .addEntry("big.bin", bigSize, bigCrc, TIME, () -> new ZeroChannel(bigSize))
                .addEntry("small.txt", small.length, crc(small), TIME, content(small))
                .get();
        assertTrue(archive.getSize() > bigSize);
        try (ZipFile zipFile = ZipFile.builder().setSeekableByteChannel(new ArchiveChannel(archive)).get()) {
            final ZipArchiveEntry big = zipFile.getEntry("big.bin");
            assertEquals(bigSize, big.getSize());
            assertEquals(bigCrc, big.getCrc());
            try (InputStream in = zipFile.getInputStream(big)) {
                final byte[] start = new byte[1024];
                assertEquals(start.length, IOUtils.read(in, start));
                assertArrayEquals(new byte[start.length], start);
            }
            final ZipArchiveEntry after = zipFile.getEntry("small.txt");
            assertTrue(after.getLocalHeaderOffset() > 0xFFFF_FFFFL);
            try (InputStream in = zipFile.getInputStream(after)) {
                assertArrayEquals(small, IOUtils.toByteArray(in));
            }
        }
        assertThrows(Zip64RequiredException.class, () -> StoredZipArchive.builder().setZip64Mode(Zip64Mode.Never)
                .addEntry("big.bin", bigSize, bigCrc, TIME, () -> new ZeroChannel(bigSize)).get());
    }

    @Test
    void testManyEntriesUseZip64() throws IOException {
        final int count = 70_000;
        final IOSupplier<SeekableByteChannel> empty = content(new byte[0]);
        final StoredZipArchive.Builder builder = StoredZipArchive.builder();
        for (int i = 0; i < count; i++) {
            builder.addEntry("entry-" + i, 0, 0, TIME, empty);
        }
        final StoredZipArchive archive = builder.get();
        assertEquals(count, archive.getEntryCount());
        final byte[] zip = toByteArray(archive);
        try (ZipFile zipFile = ZipFile.builder().setSeekableByteChannel(new SeekableInMemoryByteChannel(zip)).get()) {
            int found = 0;
            final Enumeration<ZipArchiveEntry> entries = zipFile.getEntries();
            while (entries.hasMoreElements()) {
                entries.nextElement();
                found++;
            }
            assertEquals(count, found);
        }
        final Path file = tempDir.resolve("many.zip");
        Files.write(file, zip);
        try (java.util.zip.ZipFile zipFile = new java.util.zip.ZipFile(file.toFile())) {
            assertEquals(count, zipFile.size());
        }
        final StoredZipArchive.Builder never = StoredZipArchive.builder().setZip64Mode(Zip64Mode.Never);
        for (int i = 0; i < count; i++) {
            never.addEntry("entry-" + i, 0, 0, TIME, empty);
        }
        assertThrows(Zip64RequiredException.class, never::get);
    }

    @Test
    void testNoZip64WhenNotNeeded() throws IOException {
        final StoredZipArchive archive = addAll(StoredZipArchive.builder(), sampleContents()).get();
        try (ZipFile zipFile = ZipFile.builder().setSeekableByteChannel(new SeekableInMemoryByteChannel(toByteArray(archive))).get()) {
            final Enumeration<ZipArchiveEntry> entries = zipFile.getEntries();
            while (entries.hasMoreElements()) {
                assertNull(entries.nextElement().getExtraField(Zip64ExtendedInformationExtraField.HEADER_ID));
            }
        }
    }

    @Test
    void testOutputIsDeterministic() throws IOException {
        final byte[] first = toByteArray(addAll(StoredZipArchive.builder(), sampleContents()).get());
        final byte[] second = toByteArray(addAll(StoredZipArchive.builder(), sampleContents()).get());
        assertArrayEquals(first, second);
    }

    @Test
    void testRandomRangesMatchCompleteArchive() throws IOException {
        final StoredZipArchive archive = addAll(StoredZipArchive.builder().setBufferSize(100), sampleContents()).get();
        final byte[] full = toByteArray(archive);
        assertEquals(archive.getSize(), full.length);
        final Random random = new Random(1);
        for (int i = 0; i < 2000; i++) {
            final int offset = random.nextInt(full.length + 1);
            final int length = random.nextInt(full.length - offset + 1);
            assertArrayEquals(Arrays.copyOfRange(full, offset, offset + length), toByteArray(archive, offset, length), offset + "+" + length);
        }
        // concatenated ranges, as a resumed download would see them
        final ByteArrayOutputStream resumed = new ByteArrayOutputStream();
        long position = 0;
        while (position < full.length) {
            final long length = Math.min(1 + random.nextInt(5000), full.length - position);
            archive.writeTo(resumed, position, length);
            position += length;
        }
        assertArrayEquals(full, resumed.toByteArray());
    }

    @ParameterizedTest
    @EnumSource(Zip64Mode.class)
    void testReadableByCommonsAndJdk(final Zip64Mode mode) throws IOException {
        final Map<String, byte[]> contents = sampleContents();
        final StoredZipArchive archive = addAll(StoredZipArchive.builder().setZip64Mode(mode), contents).get();
        assertEquals(contents.size(), archive.getEntryCount());
        final byte[] zip = toByteArray(archive);
        assertEquals(archive.getSize(), zip.length);
        assertReadableByCommons(zip, contents);
        // Java 8's java.util.zip.ZipFile ignores a local header offset that is only stored in the Zip64 extra field,
        // which is why Zip64Mode.AlwaysWithCompatibility exists.
        assertReadableByJdk(zip, contents, tempDir, !(mode == Zip64Mode.Always && SystemUtils.IS_JAVA_1_8));
    }

    @Test
    void testSizeMismatchIsDetected() throws IOException {
        final byte[] data = "some data".getBytes(StandardCharsets.UTF_8);
        final byte[] longer = "some data, but longer".getBytes(StandardCharsets.UTF_8);
        final StoredZipArchive archive = StoredZipArchive.builder().addEntry("x", data.length, crc(data), TIME, content(longer)).get();
        assertThrows(ZipException.class, () -> archive.writeTo(NullOutputStream.INSTANCE));
        final StoredZipArchive unverified = StoredZipArchive.builder().setVerifyContent(false)
                .addEntry("x", data.length, crc(data), TIME, content(longer)).get();
        unverified.writeTo(NullOutputStream.INSTANCE);
    }

    @Test
    void testTruncatedContentIsDetected() throws IOException {
        final byte[] data = "some data".getBytes(StandardCharsets.UTF_8);
        final StoredZipArchive archive = StoredZipArchive.builder().setVerifyContent(false)
                .addEntry("x", data.length + 5, crc(data), TIME, content(data)).get();
        assertThrows(EOFException.class, () -> archive.writeTo(NullOutputStream.INSTANCE));
    }
}
