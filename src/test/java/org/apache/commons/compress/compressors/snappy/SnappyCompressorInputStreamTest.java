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
package org.apache.commons.compress.compressors.snappy;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

import org.apache.commons.compress.compressors.CompressorException;
import org.apache.commons.compress.utils.ByteUtils;
import org.apache.commons.io.IOUtils;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Tests {@link SnappyCompressorInputStream}.
 */
class SnappyCompressorInputStreamTest {

    @Test
    void testEmptyStreamAndReadArguments() throws IOException {
        final byte[] buffer = new byte[3];
        try (SnappyCompressorInputStream in = new SnappyCompressorInputStream(new ByteArrayInputStream(new byte[] { 0 }))) {
            assertThrows(NullPointerException.class, () -> in.read(null, 0, 1));
            assertThrows(IndexOutOfBoundsException.class, () -> in.read(buffer, -1, 1));
            assertThrows(IndexOutOfBoundsException.class, () -> in.read(buffer, 0, -1));
            assertThrows(IndexOutOfBoundsException.class, () -> in.read(buffer, 2, 2));
            assertEquals(0, in.read(buffer, buffer.length, 0));
            assertEquals(-1, in.read());
            assertEquals(-1, in.read(buffer, 1, 1));
            assertEquals(-1, in.read());
            assertEquals(0, in.read(buffer, buffer.length, 0));
            assertThrows(NullPointerException.class, () -> in.read(null, 0, 0));
            assertThrows(IndexOutOfBoundsException.class, () -> in.read(buffer, 2, Integer.MAX_VALUE));
        }
    }

    @Test
    void testLargestSupportedLiteralLength() throws IOException {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeUncompressedSize(out, Integer.MAX_VALUE);
        out.write(0xfc);
        ByteUtils.toLittleEndian(out, Integer.MAX_VALUE - 1L, 4);
        out.write('a');
        // Only supply the first byte, so the accepted length can be checked without allocating gigabytes.
        try (SnappyCompressorInputStream in = new SnappyCompressorInputStream(new ByteArrayInputStream(out.toByteArray()))) {
            assertEquals(Integer.MAX_VALUE, in.getUncompressedSize());
            assertEquals('a', in.read());
            final CompressorException exception = assertThrows(CompressorException.class, () -> in.read());
            assertEquals("Premature end of stream reading literal", exception.getMessage());
        }
    }

    @ParameterizedTest
    @CsvSource({ "1, 0", "60, 0", "61, 1", "256, 1", "257, 2", "65536, 2", "65537, 3", "16777216, 3", "16777217, 4" })
    void testLiteralLengthEncodings(final int length, final int lengthBytes) throws IOException {
        final byte[] expected = new byte[length];
        for (int i = 0; i < expected.length; i++) {
            expected[i] = (byte) i;
        }
        final ByteArrayOutputStream out = new ByteArrayOutputStream(length + 10);
        writeUncompressedSize(out, length);
        if (lengthBytes == 0) {
            out.write((length - 1) << 2);
        } else {
            out.write((59 + lengthBytes) << 2);
            ByteUtils.toLittleEndian(out, length - 1L, lengthBytes);
        }
        out.write(expected);
        try (SnappyCompressorInputStream in = new SnappyCompressorInputStream(new ByteArrayInputStream(out.toByteArray()))) {
            assertEquals(length, in.getUncompressedSize());
            assertArrayEquals(expected, IOUtils.toByteArray(in));
            assertEquals(out.size(), in.getCompressedCount());
            assertEquals(-1, in.read());
        }
    }

    @Test
    void testManyLiteralBlocks() throws IOException {
        final byte[] expected = new byte[50_000];
        Arrays.fill(expected, (byte) 'a');
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeUncompressedSize(out, expected.length);
        for (final byte value : expected) {
            out.write(0); // A one-byte literal.
            out.write(value);
        }
        try (SnappyCompressorInputStream in = new SnappyCompressorInputStream(new ByteArrayInputStream(out.toByteArray()))) {
            assertArrayEquals(expected, IOUtils.toByteArray(in));
            assertEquals(out.size(), in.getCompressedCount());
        }
    }

    @ParameterizedTest
    @ValueSource(ints = { 0, 1, 2, 5, 32 })
    void testMixedBlocksAndReadBoundaries(final int readSize) throws IOException {
        // Literal abcd, each of the three copy types with length 4 and offset 4, then literal xy.
        final byte[] input = { 18, 12, 'a', 'b', 'c', 'd', 1, 4, 14, 4, 0, 15, 4, 0, 0, 0, 4, 'x', 'y' };
        final byte[] expected = "abcdabcdabcdabcdxy".getBytes(StandardCharsets.US_ASCII);
        final ByteArrayOutputStream actual = new ByteArrayOutputStream();
        final byte[] buffer = new byte[readSize + 4];
        Arrays.fill(buffer, (byte) 0x7f);
        // A small window also exercises sliding the history buffer during the copies.
        try (SnappyCompressorInputStream in = new SnappyCompressorInputStream(new ByteArrayInputStream(input), 4)) {
            assertEquals(0, in.read(buffer, 2, 0));
            assertEquals(1, in.getCompressedCount()); // Only the size header has been consumed.
            if (readSize == 0) {
                int value;
                while ((value = in.read()) != -1) {
                    actual.write(value);
                }
            } else {
                int count;
                while ((count = in.read(buffer, 2, readSize)) != -1) {
                    assertTrue(count > 0);
                    actual.write(buffer, 2, count);
                    assertEquals(0, in.read(buffer, 2, 0));
                }
            }
            assertEquals(0x7f, buffer[0]);
            assertEquals(0x7f, buffer[1]);
            assertEquals(0x7f, buffer[buffer.length - 2]);
            assertEquals(0x7f, buffer[buffer.length - 1]);
            assertArrayEquals(expected, actual.toByteArray());
            assertEquals(input.length, in.getCompressedCount());
            assertEquals(-1, in.read());
            assertEquals(-1, in.read(buffer, 1, 1));
            assertEquals(0, in.read(buffer, 2, 0));
        }
    }

    @ParameterizedTest
    @CsvSource({ "1, false", "1, true", "2, false", "2, true", "3, false", "3, true" })
    void testOverlappingBackReferenceAtEndOfStream(final int type, final boolean singleByteRead) throws IOException {
        final int copyLength = type == 1 ? 11 : 64;
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(copyLength + 1);
        out.write(0); // A one-byte literal followed by a copy that overlaps its source.
        out.write('a');
        out.write(type == 1 ? (copyLength - 4) << 2 | type : (copyLength - 1) << 2 | type);
        ByteUtils.toLittleEndian(out, 1, type == 3 ? 4 : type);
        final byte[] expected = new byte[copyLength + 1];
        Arrays.fill(expected, (byte) 'a');
        // Use a small history buffer so longer copies require multiple fills.
        try (SnappyCompressorInputStream in = new SnappyCompressorInputStream(new ByteArrayInputStream(out.toByteArray()), 4)) {
            if (singleByteRead) {
                for (final byte value : expected) {
                    assertEquals(value, in.read());
                }
            } else {
                assertArrayEquals(expected, IOUtils.toByteArray(in));
            }
            assertEquals(-1, in.read());
            assertEquals(-1, in.read(new byte[1]));
            assertEquals(out.size(), in.getCompressedCount());
        }
    }

    @ParameterizedTest
    @ValueSource(longs = { 0x7fffffffL, 0x80000000L, 0xfffffffeL, 0xffffffffL })
    void testRejectsOverflowingLiteralLength(final long storedLength) throws IOException {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(1);
        out.write(0xfc);
        ByteUtils.toLittleEndian(out, storedLength, 4);
        out.write('a');
        final ByteArrayInputStream bytes = new ByteArrayInputStream(out.toByteArray());
        try (SnappyCompressorInputStream in = new SnappyCompressorInputStream(bytes)) {
            final CompressorException exception = assertThrows(CompressorException.class, () -> in.read());
            assertTrue(exception.getMessage().startsWith("Illegal literal length"));
            assertEquals(1, bytes.available(), "Invalid lengths must be rejected before reading literal data.");
        }
    }

    @ParameterizedTest
    @CsvSource({ "1, false", "1, true", "20000, false", "20000, true" })
    void testRejectsWrappedLiteralLength(final int blockCount, final boolean singleByteRead) throws IOException {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(1);
        final byte[] emptyLiteral = { (byte) 0xfc, (byte) 0xff, (byte) 0xff, (byte) 0xff, (byte) 0xff };
        for (int i = 0; i < blockCount; i++) {
            out.write(emptyLiteral);
        }
        out.write(0);
        out.write('a'); // A valid literal must not hide the preceding malformed block.
        final ByteArrayInputStream bytes = new ByteArrayInputStream(out.toByteArray());
        try (SnappyCompressorInputStream in = new SnappyCompressorInputStream(bytes)) {
            final CompressorException exception = assertThrows(CompressorException.class, () -> {
                if (singleByteRead) {
                    in.read();
                } else {
                    in.read(new byte[3], 1, 1);
                }
            });
            assertEquals("Illegal literal length -1", exception.getMessage());
            assertEquals((blockCount - 1) * emptyLiteral.length + 2, bytes.available(), "The first malformed literal must be rejected.");
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void testRejectsWrappedLiteralLengthAfterValidData(final boolean backReference) throws IOException {
        final byte[] expected = (backReference ? "abcdabcd" : "abcd").getBytes(StandardCharsets.US_ASCII);
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(expected.length + 1);
        out.write(12); // Literal abcd.
        out.write(expected, 0, 4);
        if (backReference) {
            out.write(1); // Copy four bytes from offset four.
            out.write(4);
        }
        out.write(new byte[] { (byte) 0xfc, (byte) 0xff, (byte) 0xff, (byte) 0xff, (byte) 0xff, 0, 'a' });
        final ByteArrayInputStream bytes = new ByteArrayInputStream(out.toByteArray());
        try (SnappyCompressorInputStream in = new SnappyCompressorInputStream(bytes)) {
            final byte[] actual = new byte[expected.length];
            assertEquals(actual.length, IOUtils.read(in, actual));
            assertArrayEquals(expected, actual);
            assertEquals(7, bytes.available());
            final CompressorException exception = assertThrows(CompressorException.class, () -> in.read(new byte[3], 1, 1));
            assertEquals("Illegal literal length -1", exception.getMessage());
            assertEquals(2, bytes.available(), "The malformed literal must be rejected before consuming the following block.");
            assertEquals(out.size() - 2, in.getCompressedCount());
        }
    }

    @Test
    void testTruncatedLiteral() throws IOException {
        try (SnappyCompressorInputStream in = new SnappyCompressorInputStream(new ByteArrayInputStream(new byte[] { 1, 0 }))) {
            final CompressorException exception = assertThrows(CompressorException.class, () -> in.read());
            assertEquals("Premature end of stream reading literal", exception.getMessage());
        }
    }

    @ParameterizedTest
    @CsvSource({ "60, 0", "61, 0", "61, 1", "62, 0", "62, 1", "62, 2", "63, 0", "63, 1", "63, 2", "63, 3" })
    void testTruncatedLiteralLength(final int tag, final int availableLengthBytes) throws IOException {
        final byte[] input = new byte[2 + availableLengthBytes];
        input[0] = 1;
        input[1] = (byte) (tag << 2);
        try (SnappyCompressorInputStream in = new SnappyCompressorInputStream(new ByteArrayInputStream(input))) {
            assertThrows(IOException.class, () -> in.read());
        }
    }

    /**
     * Writes the raw Snappy size header as a varint.
     */
    private static void writeUncompressedSize(final ByteArrayOutputStream out, final int size) {
        int remaining = size;
        while (remaining >= 0x80) {
            out.write(remaining & 0x7f | 0x80);
            remaining >>>= 7;
        }
        out.write(remaining);
    }
}
