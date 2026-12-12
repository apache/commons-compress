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
package org.apache.commons.compress.compressors.lz4;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.stream.Stream;

import org.apache.commons.compress.compressors.CompressorException;
import org.apache.commons.compress.utils.ByteUtils;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Tests frame completion when compressed blocks produce no output. */
class FramedLZ4CompressorInputStreamEmptyBlockTest {

    /** Positions of consecutive empty compressed blocks within a frame. */
    private enum Layout {
        /** No payload blocks. */
        ONLY,
        /** Empty blocks precede the payload. */
        LEADING,
        /** Empty blocks separate two payload blocks. */
        BETWEEN,
        /** Empty blocks follow the payload. */
        TRAILING
    }

    /** Checks decoded bytes and stable EOF without consuming any additional compressed bytes. */
    private static void assertDecoded(final FramedLZ4CompressorInputStream in, final byte[] expected, final boolean singleByteReads) throws IOException {
        assertArrayEquals(expected, readContent(in, singleByteReads));
        final byte[] buffer = new byte[4];
        final long atEof = in.getCompressedCount();
        assertEquals(-1, in.read());
        assertEquals(-1, in.read(buffer, 1, 2));
        assertEquals(0, in.read(buffer, 1, 0));
        assertEquals(atEof, in.getCompressedCount());
    }

    /** Reads to the first EOF using single bytes or a nonzero buffer offset, checking zero-length reads. */
    private static byte[] readContent(final FramedLZ4CompressorInputStream in, final boolean singleByteReads) throws IOException {
        final ByteArrayOutputStream actual = new ByteArrayOutputStream();
        final byte[] buffer = new byte[4];
        while (true) {
            final long before = in.getCompressedCount();
            assertEquals(0, in.read(buffer, 1, 0));
            assertEquals(before, in.getCompressedCount());
            if (singleByteReads) {
                final int value = in.read();
                if (value == -1) {
                    break;
                }
                assertTrue(value >= 0 && value <= 255);
                actual.write(value);
            } else {
                Arrays.fill(buffer, (byte) 0x5a);
                final int count = in.read(buffer, 1, 2);
                assertEquals(0x5a, buffer[0]);
                assertEquals(0x5a, buffer[3]);
                if (count == -1) {
                    break;
                }
                assertTrue(count > 0 && count <= 2);
                actual.write(buffer, 1, count);
            }
        }
        return actual.toByteArray();
    }

    /** Encodes a block's length, storage flag, and bytes, leaving any checksum to the frame builder. */
    private static byte[] block(final boolean uncompressed, final byte[] encoded) throws IOException {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteUtils.toLittleEndian(out, encoded.length | (uncompressed ? 0x80000000L : 0), 4);
        out.write(encoded);
        return out.toByteArray();
    }

    /** Supplies all checksum, dependency, layout, payload encoding, read, concatenation, and short-read combinations. */
    private static Stream<Arguments> configurations() {
        final Stream.Builder<Arguments> arguments = Stream.builder();
        for (int configuration = 0; configuration < 8; configuration++) {
            for (final Layout layout : Layout.values()) {
                for (int modes = 0; modes < 16; modes++) {
                    arguments.add(Arguments.of(flags(configuration), layout, (modes & 1) != 0, (modes & 2) != 0, (modes & 4) != 0, (modes & 8) != 0));
                }
            }
        }
        return arguments.build();
    }

    /** Supplies both frame-selection modes and read methods for every combination of frame flags. */
    private static Stream<Arguments> concatenationConfigurations() {
        final Stream.Builder<Arguments> arguments = Stream.builder();
        for (int configuration = 0; configuration < 8; configuration++) {
            for (int modes = 0; modes < 4; modes++) {
                arguments.add(Arguments.of(configuration, (modes & 1) != 0, (modes & 2) != 0));
            }
        }
        return arguments.build();
    }

    /** Builds a frame independently of FramedLZ4CompressorOutputStream, including optional checksums. */
    private static byte[] frame(final int flags, final byte[] decoded, final byte[]... blocks) throws IOException {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(new byte[] { 4, 0x22, 0x4d, 0x18 });
        final byte[] descriptor = { (byte) flags, 0x40 }; // 64 KiB maximum block size
        out.write(descriptor);
        out.write((int) (hash(descriptor, 0) >> 8) & 0xff);
        for (final byte[] block : blocks) {
            out.write(block);
            if ((flags & 0x10) != 0) {
                ByteUtils.toLittleEndian(out, hash(block, 4), 4);
            }
        }
        ByteUtils.toLittleEndian(out, 0, 4); // end mark
        if ((flags & 0x04) != 0) {
            ByteUtils.toLittleEndian(out, hash(decoded, 0), 4);
        }
        return out.toByteArray();
    }

    /** Maps configuration bits to block checksums, content checksums, and block dependency. */
    private static int flags(final int configuration) {
        return 0x40 | ((configuration & 1) != 0 ? 0x10 : 0) | ((configuration & 2) != 0 ? 0x04 : 0) | ((configuration & 4) != 0 ? 0 : 0x20);
    }

    /** Computes the format's XXHash32 checksum over the requested suffix. */
    private static long hash(final byte[] bytes, final int offset) {
        final org.apache.commons.codec.digest.XXHash32 hash = new org.apache.commons.codec.digest.XXHash32();
        hash.update(bytes, offset, bytes.length - offset);
        return hash.getValue();
    }

    /** Builds a stored block or a literal-only compressed block, including the zero-literal token for empty input. */
    private static byte[] literal(final boolean uncompressed, final byte... decoded) throws IOException {
        if (uncompressed && decoded.length > 0) {
            return block(true, decoded);
        }
        assertTrue(decoded.length < 15, "The fixture uses a single literal-length token");
        final byte[] encoded = new byte[decoded.length + 1];
        encoded[0] = (byte) (decoded.length << 4);
        System.arraycopy(decoded, 0, encoded, 1, decoded.length);
        return block(false, encoded);
    }

    /** Restricts bulk reads to one byte without changing the represented input. */
    private static InputStream shortReads(final InputStream in) {
        return new FilterInputStream(in) {
            @Override
            public int read(final byte[] bytes, final int offset, final int length) throws IOException {
                return super.read(bytes, offset, Math.min(length, 1));
            }
        };
    }

    /** Supplies every incomplete prefix of a frame with stored, empty compressed, and literal compressed blocks. */
    private static Stream<Arguments> truncations() throws IOException {
        final Stream.Builder<Arguments> arguments = Stream.builder();
        for (int configuration = 0; configuration < 4; configuration++) {
            final int flags = flags(configuration);
            final byte[] frame = frame(flags, new byte[] { 'a', 'b' }, literal(true, (byte) 'a'), literal(false), literal(false), literal(false, (byte) 'b'));
            for (int length = 0; length < frame.length; length++) {
                for (int modes = 0; modes < 4; modes++) {
                    arguments.add(Arguments.of(flags, length, (modes & 1) != 0, (modes & 2) != 0));
                }
            }
        }
        return arguments.build();
    }

    @ParameterizedTest(name = "flags={0}, layout={1}, stored={2}, singleByte={3}, concatenated={4}, shortReads={5}")
    @MethodSource("configurations")
    void testEmptyCompressedBlocks(final int flags, final Layout layout, final boolean uncompressed, final boolean singleByteReads,
            final boolean concatenated, final boolean shortReads) throws IOException {
        final byte[] a = literal(uncompressed, (byte) 'a', (byte) 0xff);
        final byte[] b = literal(uncompressed, (byte) 'b', (byte) 0);
        final byte[] empty = literal(false);
        final byte[] expected;
        final byte[][] blocks;
        switch (layout) {
        case ONLY:
            expected = new byte[0];
            blocks = new byte[][] { empty, empty };
            break;
        case LEADING:
            expected = new byte[] { 'a', (byte) 0xff };
            blocks = new byte[][] { empty, empty, a };
            break;
        case BETWEEN:
            expected = new byte[] { 'a', (byte) 0xff, 'b', 0 };
            blocks = new byte[][] { a, empty, empty, b };
            break;
        case TRAILING:
            expected = new byte[] { 'a', (byte) 0xff };
            blocks = new byte[][] { a, empty, empty };
            break;
        default:
            throw new AssertionError(layout);
        }
        final byte[] input = frame(flags, expected, blocks);
        final ByteArrayInputStream source = new ByteArrayInputStream(input);
        try (FramedLZ4CompressorInputStream in = new FramedLZ4CompressorInputStream(shortReads ? shortReads(source) : source, concatenated)) {
            assertDecoded(in, expected, singleByteReads);
            assertEquals(input.length, in.getCompressedCount());
            assertEquals(0, source.available());
        }
    }

    @ParameterizedTest
    @MethodSource("concatenationConfigurations")
    void testFrameBoundariesAfterEmptyBlocks(final int configuration, final boolean concatenated, final boolean singleByteReads) throws IOException {
        final byte[] first = frame(flags(configuration), new byte[] { 'a' }, literal(true, (byte) 'a'), literal(false), literal(false));
        // Invert all three frame options to check that each descriptor is applied independently.
        final byte[] second = frame(flags(configuration ^ 7), new byte[] { 'b' }, literal(false), literal(false), literal(false, (byte) 'b'));
        final byte[] skippable = { 0x50, 0x2a, 0x4d, 0x18, 1, 0, 0, 0, 42 };
        final ByteArrayOutputStream input = new ByteArrayOutputStream();
        input.write(first);
        input.write(skippable);
        input.write(second);
        input.write(skippable);
        final ByteArrayInputStream source = new ByteArrayInputStream(input.toByteArray());
        try (FramedLZ4CompressorInputStream in = new FramedLZ4CompressorInputStream(shortReads(source), concatenated)) {
            assertDecoded(in, concatenated ? new byte[] { 'a', 'b' } : new byte[] { 'a' }, singleByteReads);
            final int consumed = concatenated ? input.size() : first.length;
            assertEquals(consumed, in.getCompressedCount());
            assertEquals(input.size() - consumed, source.available());
        }
    }

    @ParameterizedTest
    @CsvSource({ "0, false", "0, true", "1, false", "1, true", "2, false", "2, true", "3, false", "3, true" })
    void testPreservesHistoryAcrossEmptyBlocks(final int configuration, final boolean singleByteReads) throws IOException {
        final byte[] first = "abcdefgh".getBytes(StandardCharsets.US_ASCII);
        final byte[] expected = "abcdefghabcdefghXYZ12".getBytes(StandardCharsets.US_ASCII);
        // An eight-byte match at offset eight refers to the preceding block, then five final literals.
        final byte[] match = { 0x04, 8, 0, 0x50, 'X', 'Y', 'Z', '1', '2' };
        final byte[] input = frame(flags(configuration | 4), expected, literal(true, first), literal(false), literal(false), block(false, match));
        try (FramedLZ4CompressorInputStream in = new FramedLZ4CompressorInputStream(new ByteArrayInputStream(input))) {
            assertDecoded(in, expected, singleByteReads);
            assertEquals(input.length, in.getCompressedCount());
        }
    }

    @ParameterizedTest
    @CsvSource({ "0, false", "0, true", "1, false", "1, true", "2, false", "2, true", "3, false", "3, true" })
    void testRejectsBadBlockChecksum(final int blockIndex, final boolean singleByteReads) throws IOException {
        final byte[][] blocks = { literal(true, (byte) 'a'), literal(false), literal(false), literal(false, (byte) 'b') };
        final byte[] input = frame(0x74, new byte[] { 'a', 'b' }, blocks);
        int checksumOffset = 7;
        for (int i = 0; i < blockIndex; i++) {
            checksumOffset += blocks[i].length + 4;
        }
        checksumOffset += blocks[blockIndex].length;
        input[checksumOffset] ^= 1;
        final IOException ex = assertThrows(CompressorException.class, () -> {
            try (FramedLZ4CompressorInputStream in = new FramedLZ4CompressorInputStream(new ByteArrayInputStream(input))) {
                readContent(in, singleByteReads);
            }
        });
        assertTrue(ex.getMessage().contains("block checksum mismatch"));
    }

    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void testRejectsBadContentChecksumAfterEmptyBlocks(final boolean singleByteReads) throws IOException {
        final byte[] input = frame(0x74, new byte[0], literal(false), literal(false));
        input[input.length - 1] ^= 1;
        final IOException ex = assertThrows(CompressorException.class, () -> {
            try (FramedLZ4CompressorInputStream in = new FramedLZ4CompressorInputStream(new ByteArrayInputStream(input))) {
                readContent(in, singleByteReads);
            }
        });
        assertTrue(ex.getMessage().contains("content checksum mismatch"));
    }

    @ParameterizedTest
    @CsvSource({ "false, false", "false, true", "true, false", "true, true" })
    void testTrailingGarbageAfterEmptyBlocks(final boolean concatenated, final boolean singleByteReads) throws IOException {
        final byte[] frame = frame(0x74, new byte[0], literal(false), literal(false));
        final byte[] input = Arrays.copyOf(frame, frame.length + 4);
        Arrays.fill(input, frame.length, input.length, (byte) 42);
        try (FramedLZ4CompressorInputStream in = new FramedLZ4CompressorInputStream(new ByteArrayInputStream(input), concatenated)) {
            if (concatenated) {
                final IOException ex = assertThrows(CompressorException.class, () -> readContent(in, singleByteReads));
                assertTrue(ex.getMessage().contains("followed by garbage"));
            } else {
                assertDecoded(in, new byte[0], singleByteReads);
                assertEquals(frame.length, in.getCompressedCount());
            }
        }
    }

    @ParameterizedTest(name = "flags={0}, truncatedLength={1}, singleByte={2}, concatenated={3}")
    @MethodSource("truncations")
    void testTruncationAtEveryOffset(final int flags, final int length, final boolean singleByteReads, final boolean concatenated) throws IOException {
        final byte[] expected = { 'a', 'b' };
        final byte[] frame = frame(flags, expected, literal(true, (byte) 'a'), literal(false), literal(false), literal(false, (byte) 'b'));
        assertThrows(IOException.class, () -> {
            try (FramedLZ4CompressorInputStream in = new FramedLZ4CompressorInputStream(shortReads(new ByteArrayInputStream(Arrays.copyOf(frame, length))),
                    concatenated)) {
                readContent(in, singleByteReads);
            }
        });
    }
}
