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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.zip.CRC32;

import org.apache.commons.compress.MemoryLimitException;
import org.apache.commons.compress.archivers.ArchiveException;
import org.apache.commons.io.channels.ByteArraySeekableByteChannel;
import org.apache.commons.io.output.UnsynchronizedByteArrayOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Tests substream metadata parsing through the public archive builder.
 */
class SevenZSubStreamsInfoTest {

    /**
     * Builds a COPY folder containing {@code count} zero bytes and optionally one named entry for each byte.
     *
     * @param count      the number of bytes in the folder.
     * @param subStreams the complete substream information section.
     * @param folderCrc  whether the folder has a CRC.
     * @param files      whether to include file entries.
     * @return the archive bytes.
     */
    private static byte[] archive(final int count, final byte[] subStreams, final boolean folderCrc, final boolean files) {
        return archive(new int[] {count}, subStreams, folderCrc, files);
    }

    private static byte[] archive(final int[] counts, final byte[] subStreams, final boolean folderCrc, final boolean files) {
        final int count = Arrays.stream(counts).sum();
        final byte[] data = new byte[count];
        final UnsynchronizedByteArrayOutputStream header = UnsynchronizedByteArrayOutputStream.builder().get();
        header.write(NID.kHeader);
        header.write(NID.kMainStreamsInfo);
        header.write(NID.kPackInfo);
        header.write(0); // packPos
        header.write(counts.length);
        header.write(NID.kSize);
        for (final int size : counts) {
            writeUint64(header, size);
        }
        header.write(NID.kEnd);
        header.write(NID.kUnpackInfo);
        header.write(NID.kFolder);
        header.write(counts.length);
        header.write(0); // not external
        for (int i = 0; i < counts.length; i++) {
            header.write(1); // one coder
            header.write(1); // one byte coder id, one input and one output
            header.write(0); // COPY
        }
        header.write(NID.kCodersUnpackSize);
        for (final int size : counts) {
            writeUint64(header, size);
        }
        if (folderCrc) {
            header.write(NID.kCRC);
            header.write(1); // all CRCs defined
            for (final int size : counts) {
                writeCrc(header, new byte[size]);
            }
        }
        header.write(NID.kEnd);
        header.write(subStreams, 0, subStreams.length);
        header.write(NID.kEnd);
        if (files) {
            header.write(NID.kFilesInfo);
            writeUint64(header, count);
            header.write(NID.kName);
            writeUint64(header, 1L + 4L * count);
            header.write(0); // not external
            for (int i = 0; i < count; i++) {
                header.write('a');
                header.write(0);
                header.write(0);
                header.write(0);
            }
            header.write(NID.kEnd);
        }
        header.write(NID.kEnd);
        return archive(data, header.toByteArray());
    }

    private static byte[] archive(final byte[] data, final byte[] headerBytes) {
        final CRC32 crc = new CRC32();
        crc.update(headerBytes);
        final ByteBuffer start = ByteBuffer.allocate(20).order(ByteOrder.LITTLE_ENDIAN);
        start.putLong(data.length);
        start.putLong(headerBytes.length);
        start.putInt((int) crc.getValue());
        crc.reset();
        crc.update(start.array());
        final ByteBuffer result = ByteBuffer.allocate(32 + data.length + headerBytes.length).order(ByteOrder.LITTLE_ENDIAN);
        result.put(SevenZFile.SIGNATURE).put((byte) 0).put((byte) 4).putInt((int) crc.getValue());
        result.put(start.array()).put(data).put(headerBytes);
        return result.array();
    }

    private static SevenZFile open(final byte[] archive, final int limitKiB) throws IOException {
        return SevenZFile.builder().setChannel(ByteArraySeekableByteChannel.builder().setByteArray(archive).get()).setMaxMemoryLimitKiB(limitKiB).get();
    }

    /**
     * Builds substream information with explicit counts and optional sizes and CRCs.
     *
     * @param count    the declared count, or {@code -1} to use the default of one substream.
     * @param numSizes the number of one byte sizes to write, or {@code -1} to omit the size section.
     * @param crc      whether to write CRCs for all substreams.
     * @return the substream information bytes.
     */
    private static byte[] subStreams(final int count, final int numSizes, final boolean crc) {
        final UnsynchronizedByteArrayOutputStream info = UnsynchronizedByteArrayOutputStream.builder().get();
        info.write(NID.kSubStreamsInfo);
        if (count >= 0) {
            info.write(NID.kNumUnpackStream);
            writeUint64(info, count);
        }
        if (numSizes >= 0) {
            info.write(NID.kSize);
            for (int i = 0; i < numSizes; i++) {
                info.write(1);
            }
        }
        if (crc) {
            info.write(NID.kCRC);
            info.write(1); // all CRCs defined
            for (int i = 0; i < count; i++) {
                writeCrc(info, new byte[1]);
            }
        }
        info.write(NID.kEnd);
        return info.toByteArray();
    }

    private static byte[] subStreams(final int[] counts, final boolean sizes) {
        final UnsynchronizedByteArrayOutputStream info = UnsynchronizedByteArrayOutputStream.builder().get();
        info.write(NID.kSubStreamsInfo);
        info.write(NID.kNumUnpackStream);
        for (final int count : counts) {
            writeUint64(info, count);
        }
        if (sizes) {
            info.write(NID.kSize);
            for (final int count : counts) {
                for (int i = 1; i < count; i++) {
                    info.write(1);
                }
            }
        }
        info.write(NID.kEnd);
        return info.toByteArray();
    }

    private static void writeCrc(final UnsynchronizedByteArrayOutputStream out, final byte[] data) {
        final CRC32 crc = new CRC32();
        crc.update(data);
        for (int i = 0; i < Integer.BYTES; i++) {
            out.write((int) (crc.getValue() >>> (i * Byte.SIZE)) & 0xff);
        }
    }

    private static void writeUint64(final UnsynchronizedByteArrayOutputStream out, final long value) {
        out.write(0xff);
        for (int i = 0; i < Long.BYTES; i++) {
            out.write((int) (value >>> (i * Byte.SIZE)) & 0xff);
        }
    }

    @Test
    void testAggregateEncodedHeaderMemoryLimit() {
        final byte[] plain = archive(1000, subStreams(1000, 999, false), false, false);
        // Reuse the same stream declarations as an encoded header. Its contents must not be decoded before the budget check.
        final byte[] encodedHeader = Arrays.copyOfRange(plain, 32 + 1000 + 1, plain.length - 1);
        encodedHeader[0] = NID.kEncodedHeader;
        final byte[] encoded = archive(new byte[1000], encodedHeader);
        final MemoryLimitException exception = assertThrows(MemoryLimitException.class, () -> open(encoded, 20).close());
        assertEquals(32, exception.getMemoryNeededInKb());
        assertEquals(20, exception.getMemoryLimitInKiBLong());
    }

    @Test
    void testAggregateMemoryLimit() throws IOException {
        final byte[] bytes = archive(1000, subStreams(1000, 999, false), false, false);
        // The header and substream arrays each fit in 20 KiB, but the conservative aggregate estimate does not.
        final MemoryLimitException exception = assertThrows(MemoryLimitException.class, () -> open(bytes, 20).close());
        assertEquals(32, exception.getMemoryNeededInKb());
        assertEquals(20, exception.getMemoryLimitInKiBLong());
        try (SevenZFile file = open(bytes, 64)) {
            assertEquals(0, file.stream().count());
        }
    }

    @Test
    void testCombinedCountOverflow() {
        final UnsynchronizedByteArrayOutputStream info = UnsynchronizedByteArrayOutputStream.builder().get();
        info.write(NID.kSubStreamsInfo);
        info.write(NID.kNumUnpackStream);
        writeUint64(info, Integer.MAX_VALUE);
        writeUint64(info, 1);
        info.write(NID.kEnd);
        final byte[] bytes = archive(new int[] {0, 0}, info.toByteArray(), false, false);
        final ArchiveException exception = assertThrows(ArchiveException.class, () -> open(bytes, Integer.MAX_VALUE).close());
        assertTrue(exception.getMessage().contains("totalUnpackStreams"));
    }

    @ParameterizedTest
    @ValueSource(ints = {-1, 1})
    void testDefaultAndExplicitSingleSubstream(final int count) throws IOException {
        try (SevenZFile file = open(archive(1, subStreams(count, -1, false), true, true), 64)) {
            final SevenZArchiveEntry entry = file.getNextEntry();
            assertNotNull(entry);
            assertEquals(1, entry.getSize());
            assertFalse(entry.getHasCrc());
            assertEquals(0, file.read());
            assertEquals(-1, file.read());
            assertNull(file.getNextEntry());
        }
    }

    @Test
    void testInheritedFolderCrc() throws IOException {
        final byte[] info = {(byte) NID.kSubStreamsInfo, (byte) NID.kCRC, 1, (byte) NID.kEnd};
        try (SevenZFile file = open(archive(1, info, true, true), 64)) {
            final SevenZArchiveEntry entry = file.getNextEntry();
            assertNotNull(entry);
            assertTrue(entry.getHasCrc());
            assertEquals(0, file.read());
            assertEquals(-1, file.read());
        }
    }

    @Test
    void testLargeValidArchive() throws IOException {
        final int count = 131_072;
        try (SevenZFile file = open(archive(count, subStreams(count, count - 1, false), false, true), 65_536)) {
            assertEquals(count, file.stream().count());
            assertEquals(1, file.getNextEntry().getSize());
            assertEquals(0, file.read());
        }
    }

    @Test
    void testMetadataMemoryLimitRoundsUp() throws IOException {
        final byte[] bytes = archive(20, subStreams(20, 19, false), false, true);
        final MemoryLimitException exception = assertThrows(MemoryLimitException.class, () -> open(bytes, 4).close());
        assertEquals(5, exception.getMemoryNeededInKb());
        assertEquals(4, exception.getMemoryLimitInKiBLong());
        try (SevenZFile file = open(bytes, 5)) {
            assertEquals(20, file.stream().count());
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {2, 100_000, Integer.MAX_VALUE - 1})
    void testMissingSizes(final int count) {
        final byte[] bytes = archive(0, subStreams(count, -1, false), false, false);
        final ArchiveException exception = assertThrows(ArchiveException.class, () -> open(bytes, Integer.MAX_VALUE).close());
        assertEquals("7z archive: Missing substream sizes", exception.getMessage());
    }

    @Test
    void testMissingSizesWithEmptyFolder() {
        // The total stream count equals the folder count, but the second folder still needs an explicit size.
        final int[] counts = {0, 2};
        final byte[] bytes = archive(counts, subStreams(counts, false), false, true);
        final ArchiveException exception = assertThrows(ArchiveException.class, () -> open(bytes, 64).close());
        assertEquals("7z archive: Missing substream sizes", exception.getMessage());
    }

    @Test
    void testMixedFolderCounts() throws IOException {
        final int[] counts = {0, 1, 0, 2};
        try (SevenZFile file = open(archive(counts, subStreams(counts, true), false, true), 64)) {
            for (int i = 0; i < 3; i++) {
                final SevenZArchiveEntry entry = file.getNextEntry();
                assertNotNull(entry);
                assertEquals(1, entry.getSize());
                assertEquals(0, file.read());
                assertEquals(-1, file.read());
            }
            assertNull(file.getNextEntry());
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void testMultipleSubstreams(final boolean crc) throws IOException {
        try (SevenZFile file = open(archive(2, subStreams(2, 1, crc), false, true), 64)) {
            for (int i = 0; i < 2; i++) {
                final SevenZArchiveEntry entry = file.getNextEntry();
                assertNotNull(entry);
                assertEquals(1, entry.getSize());
                assertEquals(crc, entry.getHasCrc());
                assertEquals(0, file.read());
                assertEquals(-1, file.read());
            }
            assertNull(file.getNextEntry());
        }
    }

    @Test
    void testTruncatedSizes() {
        final byte[] bytes = archive(0, subStreams(100_000, 1, false), false, false);
        final ArchiveException exception = assertThrows(ArchiveException.class, () -> open(bytes, Integer.MAX_VALUE).close());
        assertTrue(exception.getMessage().contains(String.format("expecting %,d bytes", 99_999)));
    }

    @ParameterizedTest
    @ValueSource(ints = {-1, 0})
    void testZeroSubstreams(final int numSizes) throws IOException {
        try (SevenZFile file = open(archive(0, subStreams(0, numSizes, false), false, true), 64)) {
            assertNull(file.getNextEntry());
        }
    }
}
