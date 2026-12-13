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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;

import org.apache.commons.codec.digest.PureJavaCrc32C;
import org.apache.commons.compress.AbstractTest;
import org.apache.commons.compress.archivers.zip.ZipFile;
import org.apache.commons.compress.compressors.CompressorException;
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream;
import org.apache.commons.compress.utils.ByteUtils;
import org.apache.commons.io.IOUtils;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

public final class FramedSnappyCompressorInputStreamTest extends AbstractTest {

    private static byte[] generateTestData(final int inputSize) {
        final byte[] arr = new byte[inputSize];
        for (int i = 0; i < arr.length; i++) {
          arr[i] = (byte) (65 + i % 10);
        }

        return arr;
    }

    /**
     * Supplies malformed chunks to place after valid non-data chunks.
     */
    private static Stream<Arguments> malformedChunks() {
        return Stream.of(
                Arguments.of(new byte[] { (byte) 0xfe, 1 }, "Premature end of data"),
                Arguments.of(new byte[] { (byte) 0x80, 3, 0, 0, 0 }, "Premature end of stream"),
                Arguments.of(new byte[] { (byte) 0xfe, 2, 0, 0, 0 }, "Premature end of stream"),
                Arguments.of(new byte[] { (byte) 0xff, 6, 0, 0, 's' }, "Not a framed Snappy stream"),
                Arguments.of(new byte[] { (byte) 0xff, 6, 0, 0, 'b', 'a', 'd', '!', '!', '!' }, "Not a framed Snappy stream"),
                Arguments.of(new byte[] { 2, 0, 0, 0 }, "Unskippable chunk with type 2 (hex 2) detected."),
                Arguments.of(new byte[] { 0x7f, 0, 0, 0 }, "Unskippable chunk with type 127 (hex 7f) detected."));
    }

    /**
     * Writes repeated stream identifiers or padding/skippable chunks with empty or three-byte payloads.
     */
    private static void writeNonDataChunks(final ByteArrayOutputStream out, final int type, final int count, final boolean empty) {
        final byte[] chunk;
        if (type == 0xff) {
            chunk = FramedSnappyCompressorInputStream.SZ_SIGNATURE;
        } else if (empty) {
            chunk = new byte[] { (byte) type, 0, 0, 0 };
        } else {
            chunk = new byte[] { (byte) type, 3, 0, 0, 0, 0, 0 };
        }
        for (int i = 0; i < count; i++) {
            out.write(chunk, 0, chunk.length);
        }
    }

    private long mask(final long x) {
        return (x >>> 15 | x << 17) + FramedSnappyCompressorInputStream.MASK_OFFSET & 0xffffFFFFL;
    }

    @Test
    void testAvailable() throws Exception {
        try (InputStream isSz = newInputStream("mixed.txt.sz");
                FramedSnappyCompressorInputStream in = new FramedSnappyCompressorInputStream(isSz)) {
            assertEquals(0, in.available()); // no chunk read so far
            assertEquals('1', in.read());
            assertEquals(3, in.available()); // remainder of first uncompressed block
            assertEquals(3, in.read(new byte[5], 0, 3));
            assertEquals('5', in.read());
            assertEquals(0, in.available()); // end of chunk, must read next one
            assertEquals(4, in.read(new byte[5], 0, 4));
            assertEquals('5', in.read());
        }
    }

    @Test
    void testChecksumUnmasking() {
        testChecksumUnmasking(0xc757L);
        testChecksumUnmasking(0xffffc757L);
    }

    private void testChecksumUnmasking(final long x) {
        assertEquals(Long.toHexString(x), Long.toHexString(FramedSnappyCompressorInputStream.unmask(mask(x))));
    }

    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void testChecksumVerifiedAfterNonDataChunks(final boolean compressed) throws IOException {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(FramedSnappyCompressorInputStream.SZ_SIGNATURE);
        for (final int type : new int[] { 0x80, 0xfd, 0xfe, 0xff }) {
            writeNonDataChunks(out, type, 1, false);
        }
        final int chunkStart = out.size();
        writeDataChunk(out, new byte[] { 1, 2, 3 }, compressed);
        final byte[] input = out.toByteArray();
        input[chunkStart + 4] ^= 1; // Corrupt the checksum after the chunk header.
        try (FramedSnappyCompressorInputStream in = new FramedSnappyCompressorInputStream(new ByteArrayInputStream(input))) {
            final CompressorException exception = assertThrows(CompressorException.class, () -> IOUtils.toByteArray(in));
            assertEquals("Checksum verification failed", exception.getMessage());
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void testChecksumVerifiedBeforeNonDataChunks(final boolean compressed) throws IOException {
        final byte[] data = { 1, 2, 3 };
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(FramedSnappyCompressorInputStream.SZ_SIGNATURE);
        writeDataChunk(out, data, compressed);
        final int chunkEnd = out.size();
        for (final int type : new int[] { 0x80, 0xfd, 0xfe, 0xff }) {
            writeNonDataChunks(out, type, 1, false);
        }
        writeDataChunk(out, new byte[] { 4, 5, 6 }, compressed);
        final byte[] input = out.toByteArray();
        input[FramedSnappyCompressorInputStream.SZ_SIGNATURE.length + 4] ^= 1;
        final ByteArrayInputStream bytes = new ByteArrayInputStream(input);
        try (FramedSnappyCompressorInputStream in = new FramedSnappyCompressorInputStream(bytes)) {
            final byte[] decoded = new byte[data.length];
            assertEquals(data.length, in.read(decoded));
            assertArrayEquals(data, decoded);
            final CompressorException exception = assertThrows(CompressorException.class, () -> in.read());
            assertEquals("Checksum verification failed", exception.getMessage());
            assertEquals(input.length - chunkEnd, bytes.available(), "Checksum verification must precede consuming the next chunk.");
        }
    }

    @Test
    void testFinishWithNoWrite() throws IOException {
        final ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        try (FramedSnappyCompressorOutputStream compressor = new FramedSnappyCompressorOutputStream(buffer)) {
            // do nothing here. this will test that flush on close doesn't throw any exceptions if no data is written.
        }
        assertTrue(buffer.size() == 10, "Only the signature gets written.");
    }

    /**
     * Something big enough to make buffers slide.
     */
    @Test
    void testLoremIpsum() throws Exception {
        final Path outputSz = newTempPath("lorem-ipsum.1");
        final Path outputGz = newTempPath("lorem-ipsum.2");
        try (InputStream isSz = newInputStream("lorem-ipsum.txt.sz")) {
            try (InputStream in = new FramedSnappyCompressorInputStream(isSz)) {
                Files.copy(in, outputSz);
            }
            try (InputStream isGz = newInputStream("lorem-ipsum.txt.gz");
                    InputStream in = new GzipCompressorInputStream(isGz)) {
                Files.copy(in, outputGz);
            }
        }

        assertArrayEquals(Files.readAllBytes(outputSz), Files.readAllBytes(outputGz));
    }

    @ParameterizedTest
    @MethodSource("malformedChunks")
    void testMalformedChunkAfterNonDataChunks(final byte[] chunk, final String message) throws IOException {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(FramedSnappyCompressorInputStream.SZ_SIGNATURE);
        for (final int type : new int[] { 0x80, 0xfd, 0xfe, 0xff }) {
            writeNonDataChunks(out, type, 1, false);
        }
        out.write(chunk);
        try (FramedSnappyCompressorInputStream in = new FramedSnappyCompressorInputStream(new ByteArrayInputStream(out.toByteArray()))) {
            final IOException exception = assertThrows(IOException.class, () -> in.read());
            assertEquals(message, exception.getMessage());
        }
    }

    @ParameterizedTest
    @ValueSource(ints = { 0x80, 0xfd, 0xfe, 0xff })
    void testManyNonDataChunksBetweenDataChunks(final int type) throws IOException {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(FramedSnappyCompressorInputStream.SZ_SIGNATURE);
        writeDataChunk(out, new byte[] { 1, 2, 3 }, true);
        writeNonDataChunks(out, type, 200_000, false);
        writeDataChunk(out, new byte[] { 4, 5, 6 }, false);
        writeNonDataChunks(out, type, 200_000, true);
        writeDataChunk(out, new byte[] { 7, 8, 9 }, true);
        try (FramedSnappyCompressorInputStream in = new FramedSnappyCompressorInputStream(new ByteArrayInputStream(out.toByteArray()))) {
            assertEquals(1, in.read());
            assertArrayEquals(new byte[] { 2, 3, 4, 5, 6, 7, 8, 9 }, IOUtils.toByteArray(in));
        }
    }

    @ParameterizedTest
    @ValueSource(ints = { 0x80, 0xfd, 0xfe, 0xff })
    void testManyNonDataChunksDoNotOverflowStack(final int type) throws IOException {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(FramedSnappyCompressorInputStream.SZ_SIGNATURE);
        writeNonDataChunks(out, type, 200_000, true);
        try (FramedSnappyCompressorInputStream in = new FramedSnappyCompressorInputStream(new ByteArrayInputStream(out.toByteArray()))) {
            assertEquals(-1, in.read());
        }
    }

    @Test
    void testMatches() throws IOException {
        assertFalse(FramedSnappyCompressorInputStream.matches(new byte[10], 10));
        final byte[] expected = readAllBytes("bla.tar.sz");
        assertFalse(FramedSnappyCompressorInputStream.matches(expected, 9));
        assertTrue(FramedSnappyCompressorInputStream.matches(expected, 10));
        assertTrue(FramedSnappyCompressorInputStream.matches(expected, 12));
    }

    @Test
    void testMultiByteReadConsistentlyReturnsMinusOneAtEof() throws IOException {
        final File input = getFile("bla.tar.sz");
        final byte[] buf = new byte[2];
        try (InputStream is = Files.newInputStream(input.toPath());
                FramedSnappyCompressorInputStream in = new FramedSnappyCompressorInputStream(is);) {
            IOUtils.toByteArray(in);
            assertEquals(-1, in.read(buf));
            assertEquals(-1, in.read(buf));
        }
    }

    @Test
    void testReadIWAFile() throws Exception {
        try (ZipFile zip = ZipFile.builder().setFile(getFile("testNumbersNew.numbers")).get()) {
            try (InputStream is = zip.getInputStream(zip.getEntry("Index/Document.iwa"))) {
                try (FramedSnappyCompressorInputStream in = new FramedSnappyCompressorInputStream(is, FramedSnappyDialect.IWORK_ARCHIVE)) {
                    Files.copy(in, newTempFile("snappyIWATest.raw").toPath());
                }
            }
        }
    }

    /**
     * @see "https://issues.apache.org/jira/browse/COMPRESS-358"
     */
    @Test
    void testReadIWAFileWithBiggerOffset() throws Exception {
        final File o = newTempFile("COMPRESS-358.raw");
        try (InputStream is = newInputStream("COMPRESS-358.iwa");
                FramedSnappyCompressorInputStream in = new FramedSnappyCompressorInputStream(is, 1 << 16, FramedSnappyDialect.IWORK_ARCHIVE);) {
            final long copied = Files.copy(in, o.toPath());
            assertEquals(copied, in.getUncompressedCount());
        }
        try (InputStream a = Files.newInputStream(o.toPath());
                InputStream e = newInputStream("COMPRESS-358.uncompressed")) {
            final byte[] expected = IOUtils.toByteArray(e);
            final byte[] actual = IOUtils.toByteArray(a);
            assertArrayEquals(expected, actual);
        }
    }

    @ParameterizedTest
    @CsvSource({ "STANDARD, 1", "STANDARD, 20000", "IWORK_ARCHIVE, 1", "IWORK_ARCHIVE, 20000" })
    void testRejectsWrappedLiteralLength(final FramedSnappyDialect dialect, final int blockCount) throws IOException {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        if (dialect.hasStreamIdentifier()) {
            out.write(FramedSnappyCompressorInputStream.SZ_SIGNATURE);
        }
        writeChunkWithWrappedLiteralLengths(out, dialect, blockCount);
        final ByteArrayInputStream bytes = new ByteArrayInputStream(out.toByteArray());
        try (FramedSnappyCompressorInputStream in = new FramedSnappyCompressorInputStream(bytes, dialect)) {
            final CompressorException exception = assertThrows(CompressorException.class, () -> in.read(new byte[3], 1, 1));
            assertEquals("Illegal literal length -1", exception.getMessage());
            assertEquals((blockCount - 1) * 5 + 2, bytes.available(), "The first malformed literal must be rejected.");
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void testRejectsWrappedLiteralLengthAfterDataChunk(final boolean compressed) throws IOException {
        final byte[] expected = { 1, 2, 3 };
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(FramedSnappyCompressorInputStream.SZ_SIGNATURE);
        writeDataChunk(out, expected, compressed);
        writeChunkWithWrappedLiteralLengths(out, FramedSnappyDialect.STANDARD, 1);
        final ByteArrayInputStream bytes = new ByteArrayInputStream(out.toByteArray());
        try (FramedSnappyCompressorInputStream in = new FramedSnappyCompressorInputStream(bytes)) {
            final byte[] actual = new byte[expected.length];
            assertEquals(actual.length, IOUtils.read(in, actual));
            assertArrayEquals(expected, actual);
            final CompressorException exception = assertThrows(CompressorException.class, () -> in.read());
            assertEquals("Illegal literal length -1", exception.getMessage());
            assertEquals(2, bytes.available(), "The malformed literal must be rejected before consuming the following block.");
        }
    }

    @Test
    void testRemainingChunkTypes() throws Exception {
        try (ByteArrayOutputStream out = new ByteArrayOutputStream();
                InputStream isSz = newInputStream("mixed.txt.sz");
                FramedSnappyCompressorInputStream in = new FramedSnappyCompressorInputStream(isSz);) {
            IOUtils.copy(in, out);
            assertArrayEquals(new byte[] { '1', '2', '3', '4', '5', '6', '7', '8', '9', '5', '6', '7', '8', '9', '5', '6', '7', '8', '9', '5', '6', '7', '8',
                    '9', '5', '6', '7', '8', '9', 10, '1', '2', '3', '4', '1', '2', '3', '4', }, out.toByteArray());
            assertEquals(out.size(), in.getUncompressedCount());
        }
    }

    @Test
    void testSingleByteReadConsistentlyReturnsMinusOneAtEof() throws IOException {
        final File input = getFile("bla.tar.sz");
        try (InputStream is = Files.newInputStream(input.toPath());
                FramedSnappyCompressorInputStream in = new FramedSnappyCompressorInputStream(is);) {
            IOUtils.toByteArray(in);
            assertEquals(-1, in.read());
            assertEquals(-1, in.read());
        }
    }

    @Test
    void testUnskippableChunk() {
        final byte[] input = { (byte) 0xff, 6, 0, 0, 's', 'N', 'a', 'P', 'p', 'Y', 2, 2, 0, 0, 1, 1 };
        try (FramedSnappyCompressorInputStream in = new FramedSnappyCompressorInputStream(new ByteArrayInputStream(input))) {
            final IOException exception = assertThrows(CompressorException.class, () -> in.read());
            assertTrue(exception.getMessage().contains("Unskippable chunk"));
        } catch (final IOException ex) {
        }
    }

    @Test
    void testWriteByteArrayVsWriteByte() throws IOException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        final byte[] bytes = "abcdefghijklmnop".getBytes();
        try (FramedSnappyCompressorOutputStream compressor = new FramedSnappyCompressorOutputStream(buffer)) {
            compressor.write(bytes);
            compressor.finish();
            compressor.close();
            assertTrue(compressor.isClosed());
        }
        final byte[] bulkOutput = buffer.toByteArray();
        buffer = new ByteArrayOutputStream();
        try (FramedSnappyCompressorOutputStream compressor = new FramedSnappyCompressorOutputStream(buffer)) {
            for (final byte element : bytes) {
                compressor.write(element);
            }
            compressor.finish();
            compressor.close();
            assertTrue(compressor.isClosed());
        }
        assertArrayEquals(bulkOutput, buffer.toByteArray());
    }

    @Test
    void testWriteDataLargerThanBufferOneCall() throws IOException {
        final int inputSize = 500_000;
        final byte[] data = generateTestData(inputSize);
        final ByteArrayOutputStream outputStream = new ByteArrayOutputStream();
        try (FramedSnappyCompressorOutputStream compressor = new FramedSnappyCompressorOutputStream(outputStream)) {
            compressor.write(data, 0, data.length);
            compressor.finish();
        }
        final byte[] compressed = outputStream.toByteArray();

        byte[] decompressed = {};
        try (ByteArrayInputStream bytesIn = new ByteArrayInputStream(compressed, 0, compressed.length);
                 FramedSnappyCompressorInputStream decompressor = new FramedSnappyCompressorInputStream(bytesIn)) {
            int i;
            final ByteArrayOutputStream decompressedOutputStream = new ByteArrayOutputStream();
            while (-1 != (i = decompressor.read())) {
                decompressedOutputStream.write(i);
            }
            decompressed = decompressedOutputStream.toByteArray();
        }
        assertArrayEquals(data, decompressed);
    }

    /**
     * Writes a compressed chunk containing malformed literal lengths followed by a valid literal.
     */
    private void writeChunkWithWrappedLiteralLengths(final ByteArrayOutputStream out, final FramedSnappyDialect dialect, final int blockCount)
            throws IOException {
        final byte[] emptyLiteral = { (byte) 0xfc, (byte) 0xff, (byte) 0xff, (byte) 0xff, (byte) 0xff };
        out.write(0); // A compressed chunk.
        ByteUtils.toLittleEndian(out, 3L + blockCount * emptyLiteral.length + (dialect.usesChecksumWithCompressedChunks() ? 4 : 0), 3);
        if (dialect.usesChecksumWithCompressedChunks()) {
            final PureJavaCrc32C checksum = new PureJavaCrc32C();
            checksum.update('a');
            ByteUtils.toLittleEndian(out, mask(checksum.getValue()), 4);
        }
        out.write(1); // The raw stream declares one output byte.
        for (int i = 0; i < blockCount; i++) {
            out.write(emptyLiteral);
        }
        out.write(0);
        out.write('a'); // Valid data and checksum must not hide the preceding malformed literal.
    }

    /**
     * Writes a small compressed or uncompressed data chunk, including its masked CRC32C.
     */
    private void writeDataChunk(final ByteArrayOutputStream out, final byte[] data, final boolean compressed) throws IOException {
        final byte[] payload;
        if (compressed) {
            final ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            try (SnappyCompressorOutputStream compressor = new SnappyCompressorOutputStream(buffer, data.length)) {
                compressor.write(data);
            }
            payload = buffer.toByteArray();
        } else {
            payload = data;
        }
        final PureJavaCrc32C checksum = new PureJavaCrc32C();
        checksum.update(data, 0, data.length);
        out.write(compressed ? 0 : 1);
        ByteUtils.toLittleEndian(out, payload.length + 4L, 3);
        ByteUtils.toLittleEndian(out, mask(checksum.getValue()), 4);
        out.write(payload);
    }

}
