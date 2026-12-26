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
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import org.apache.commons.compress.AbstractTest;
import org.apache.commons.compress.compressors.CompressorException;
import org.apache.commons.compress.compressors.CompressorStreamFactory;
import org.apache.commons.io.IOUtils;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

public final class FramedLZ4CompressorInputStreamTest extends AbstractTest {

    interface StreamWrapper {
        InputStream wrap(InputStream in) throws Exception;
    }

    /**
     * Concatenates an optional leading frame, empty frames, and a trailing frame.
     *
     * @param firstFrame      the leading frame, or an empty array to omit it.
     * @param emptyFrameCount the number of empty frames.
     * @param lastFrame       the trailing frame, which may be corrupt or truncated.
     * @return the concatenated input.
     * @throws IOException if writing fails.
     */
    private static byte[] concatenateWithEmptyFrames(final byte[] firstFrame, final int emptyFrameCount, final byte[] lastFrame) throws IOException {
        final byte[] emptyFrame = createFrame(new byte[0]);
        final ByteArrayOutputStream concatenated = new ByteArrayOutputStream();
        concatenated.write(firstFrame);
        for (int i = 0; i < emptyFrameCount; i++) {
            concatenated.write(emptyFrame);
        }
        concatenated.write(lastFrame);
        return concatenated.toByteArray();
    }

    /**
     * Creates a frame with block and content checksums.
     *
     * @param content the uncompressed content.
     * @return the encoded frame.
     * @throws IOException if compression fails.
     */
    private static byte[] createFrame(final byte[] content) throws IOException {
        final ByteArrayOutputStream frame = new ByteArrayOutputStream();
        try (FramedLZ4CompressorOutputStream out = new FramedLZ4CompressorOutputStream(frame,
                new FramedLZ4CompressorOutputStream.Parameters(FramedLZ4CompressorOutputStream.BlockSize.K64, true, true, false))) {
            out.write(content);
        }
        return frame.toByteArray();
    }

    private static byte[] duplicate(final byte[] from) {
        final byte[] to = Arrays.copyOf(from, 2 * from.length);
        System.arraycopy(from, 0, to, from.length, from.length);
        return to;
    }

    /**
     * Supplies every nonempty truncated frame length, with and without a leading payload.
     *
     * @return the leading-payload flags and truncated lengths.
     * @throws IOException if creating the frame fails.
     */
    private static Stream<Arguments> truncatedFrameLengths() throws IOException {
        final byte[] frame = createFrame(new byte[] { 1, 2, 3 });
        // Zero bytes would be a valid EOF. Every nonempty proper prefix is an incomplete frame.
        return IntStream.range(1, frame.length).boxed().flatMap(length -> Stream.of(Arguments.of(false, length), Arguments.of(true, length)));
    }

    private void expectIOException(final String fileName) {
        assertThrows(CompressorException.class, () -> {
            try (InputStream is = Files.newInputStream(getFile(fileName).toPath());
                    FramedLZ4CompressorInputStream in = new FramedLZ4CompressorInputStream(is)) {
                IOUtils.toByteArray(in);
            }
        });
    }

    private void readDoubledBlaLz4(final StreamWrapper wrapper, final boolean expectDuplicateOutput) throws Exception {
        final byte[] singleInput;
        try (InputStream i = newInputStream("bla.tar.lz4")) {
            singleInput = IOUtils.toByteArray(i);
        }
        final byte[] input = duplicate(singleInput);
        try (InputStream a = wrapper.wrap(new ByteArrayInputStream(input));
                InputStream e = newInputStream("bla.tar")) {
            final byte[] expected = IOUtils.toByteArray(e);
            final byte[] actual = IOUtils.toByteArray(a);
            assertArrayEquals(expectDuplicateOutput ? duplicate(expected) : expected, actual);
        }
    }

    @Test
    void testBackreferenceAtStartCausesIOException() {
        expectIOException("COMPRESS-490/ArrayIndexOutOfBoundsException1.lz4");
    }

    @Test
    void testBackreferenceOfSize0CausesIOException() {
        expectIOException("COMPRESS-490/ArithmeticException.lz4");
    }

    @Test
    void testBackreferenceWithOffsetTooBigCausesIOException() {
        expectIOException("COMPRESS-490/ArrayIndexOutOfBoundsException2.lz4");
    }

    @Test
    void testManyEmptyConcatenatedFramesDoNotOverflowStack() throws IOException {
        final byte[] singleEmptyFrame;
        try (ByteArrayOutputStream frame = new ByteArrayOutputStream()) {
            new FramedLZ4CompressorOutputStream(frame).close();
            singleEmptyFrame = frame.toByteArray();
        }
        final ByteArrayOutputStream concatenated = new ByteArrayOutputStream();
        for (int i = 0; i < 200_000; i++) {
            concatenated.write(singleEmptyFrame);
        }
        final byte[] input = concatenated.toByteArray();
        assertDoesNotThrow(() -> {
            try (FramedLZ4CompressorInputStream in = new FramedLZ4CompressorInputStream(new ByteArrayInputStream(input), true)) {
                assertEquals(-1, in.read());
            }
        });
    }

    @ParameterizedTest
    @CsvSource({ "false, false", "false, true", "true, false", "true, true" })
    void testManyEmptyConcatenatedFramesFollowedByPayload(final boolean withLeadingPayload, final boolean singleByteReads) throws IOException {
        final byte[] payload = new byte[1024];
        Arrays.fill(payload, (byte) 'a');
        final byte[] frame = createFrame(payload);
        final byte[] input = concatenateWithEmptyFrames(withLeadingPayload ? frame : new byte[0], 200_000, frame);
        final byte[] expected = withLeadingPayload ? duplicate(payload) : payload;
        try (FramedLZ4CompressorInputStream in = new FramedLZ4CompressorInputStream(new ByteArrayInputStream(input), true)) {
            if (singleByteReads) {
                for (final byte value : expected) {
                    assertEquals(value & 0xff, in.read());
                }
            } else {
                assertArrayEquals(expected, IOUtils.toByteArray(in));
            }
            assertEquals(-1, in.read());
            assertEquals(-1, in.read(new byte[1]));
            assertEquals(input.length, in.getCompressedCount());
        }
    }

    @Test
    void testMatches() throws IOException {
        assertFalse(FramedLZ4CompressorInputStream.matches(new byte[10], 4));
        final byte[] expected = readAllBytes("bla.tar.lz4");
        assertFalse(FramedLZ4CompressorInputStream.matches(expected, 3));
        assertTrue(FramedLZ4CompressorInputStream.matches(expected, 4));
        assertTrue(FramedLZ4CompressorInputStream.matches(expected, 5));
    }

    @Test
    void testMultiByteReadConsistentlyReturnsMinusOneAtEof() throws IOException {
        final File input = getFile("bla.tar.lz4");
        final byte[] buf = new byte[2];
        try (InputStream is = Files.newInputStream(input.toPath());
                FramedLZ4CompressorInputStream in = new FramedLZ4CompressorInputStream(is)) {
            IOUtils.toByteArray(in);
            assertEquals(-1, in.read(buf));
            assertEquals(-1, in.read(buf));
        }
    }

    @Test
    void testReadBlaDumpLz4() throws IOException {
        try (InputStream a = new FramedLZ4CompressorInputStream(newInputStream("bla.dump.lz4"));
                InputStream e = newInputStream("bla.dump")) {
            final byte[] expected = IOUtils.toByteArray(e);
            final byte[] actual = IOUtils.toByteArray(a);
            assertArrayEquals(expected, actual);
        }
    }

    @Test
    void testReadBlaLz4() throws IOException {
        try (InputStream a = new FramedLZ4CompressorInputStream(newInputStream("bla.tar.lz4"));
                InputStream e = newInputStream("bla.tar")) {
            final byte[] expected = IOUtils.toByteArray(e);
            final byte[] actual = IOUtils.toByteArray(a);
            assertArrayEquals(expected, actual);
        }
    }

    @Test
    void testReadBlaLz4ViaFactory() throws Exception {
        try (InputStream a = new CompressorStreamFactory().createCompressorInputStream(CompressorStreamFactory.getLZ4Framed(), newInputStream("bla.tar.lz4"));
                InputStream e = newInputStream("bla.tar")) {
            final byte[] expected = IOUtils.toByteArray(e);
            final byte[] actual = IOUtils.toByteArray(a);
            assertArrayEquals(expected, actual);
        }
    }

    @Test
    void testReadBlaLz4ViaFactoryAutoDetection() throws Exception {
        try (InputStream a = new CompressorStreamFactory().createCompressorInputStream(new BufferedInputStream(newInputStream("bla.tar.lz4")));
                InputStream e = newInputStream("bla.tar")) {
            final byte[] expected = IOUtils.toByteArray(e);
            final byte[] actual = IOUtils.toByteArray(a);
            assertArrayEquals(expected, actual);
        }
    }

    @Test
    void testReadBlaLz4ViaFactoryWithDecompressConcatenated() throws Exception {
        try (InputStream a = new CompressorStreamFactory().createCompressorInputStream(CompressorStreamFactory.getLZ4Framed(), newInputStream("bla.tar.lz4"),
                true);
                InputStream e = newInputStream("bla.tar")) {
            final byte[] expected = IOUtils.toByteArray(e);
            final byte[] actual = IOUtils.toByteArray(a);
            assertArrayEquals(expected, actual);
        }
    }

    @Test
    void testReadBlaLz4WithDecompressConcatenated() throws IOException {
        try (InputStream a = new FramedLZ4CompressorInputStream(newInputStream("bla.tar.lz4"), true);
                InputStream e = newInputStream("bla.tar")) {
            final byte[] expected = IOUtils.toByteArray(e);
            final byte[] actual = IOUtils.toByteArray(a);
            assertArrayEquals(expected, actual);
        }
    }

    @Test
    void testReadDoubledBlaLz4ViaFactoryWithDecompressConcatenatedFalse() throws Exception {
        readDoubledBlaLz4(in -> new CompressorStreamFactory().createCompressorInputStream(CompressorStreamFactory.getLZ4Framed(), in, false), false);
    }

    @Test
    void testReadDoubledBlaLz4ViaFactoryWithDecompressConcatenatedTrue() throws Exception {
        readDoubledBlaLz4(in -> new CompressorStreamFactory().createCompressorInputStream(CompressorStreamFactory.getLZ4Framed(), in, true), true);
    }

    @Test
    void testReadDoubledBlaLz4ViaFactoryWithoutExplicitDecompressConcatenated() throws Exception {
        readDoubledBlaLz4(in -> new CompressorStreamFactory().createCompressorInputStream(CompressorStreamFactory.getLZ4Framed(), in), false);
    }

    @Test
    void testReadDoubledBlaLz4WithDecompressConcatenatedFalse() throws Exception {
        readDoubledBlaLz4(in -> new FramedLZ4CompressorInputStream(in, false), false);
    }

    @Test
    void testReadDoubledBlaLz4WithDecompressConcatenatedTrue() throws Exception {
        readDoubledBlaLz4(in -> new FramedLZ4CompressorInputStream(in, true), true);
    }

    @Test
    void testReadDoubledBlaLz4WithoutExplicitDecompressConcatenated() throws Exception {
        readDoubledBlaLz4(FramedLZ4CompressorInputStream::new, false);
    }

    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void testReadsPayloadAfterEmptyCompressedBlocks(final boolean singleByteReads) throws IOException {
        final byte[] input = { 4, 0x22, 0x4d, 0x18, // signature
                0x60, // version 01, independent blocks, no checksums or content size
                0x70, // block size 4MB
                115, // header checksum
                1, 0, 0, (byte) 0x80, 'a', // uncompressed block
                1, 0, 0, 0, 0, // compressed block containing only a zero-literal token
                1, 0, 0, 0, 0, // another empty compressed block
                1, 0, 0, (byte) 0x80, 'b', // uncompressed block
                0, 0, 0, 0, // end mark
        };
        try (FramedLZ4CompressorInputStream in = new FramedLZ4CompressorInputStream(new ByteArrayInputStream(input))) {
            if (singleByteReads) {
                assertEquals('a', in.read());
                assertEquals('b', in.read());
            } else {
                assertArrayEquals(new byte[] { 'a', 'b' }, IOUtils.toByteArray(in));
            }
            assertEquals(-1, in.read());
            assertEquals(-1, in.read(new byte[1]));
            assertEquals(input.length, in.getCompressedCount());
        }
    }

    @Test
    void testReadsUncompressedBlocks() throws IOException {
        final byte[] input = { 4, 0x22, 0x4d, 0x18, // signature
                0x60, // flag - Version 01, block independent, no block checksum, no content size, no content checksum
                0x70, // block size 4MB
                115, // checksum
                13, 0, 0, (byte) 0x80, // 13 bytes length and uncompressed bit set
                'H', 'e', 'l', 'l', 'o', ',', ' ', 'w', 'o', 'r', 'l', 'd', '!', // content
                0, 0, 0, 0, // empty block marker
        };
        try (FramedLZ4CompressorInputStream a = new FramedLZ4CompressorInputStream(new ByteArrayInputStream(input))) {
            final byte[] actual = IOUtils.toByteArray(a);
            assertArrayEquals(new byte[] { 'H', 'e', 'l', 'l', 'o', ',', ' ', 'w', 'o', 'r', 'l', 'd', '!' }, actual);
            assertEquals(actual.length, a.getUncompressedCount());
        }
    }

    @Test
    void testReadsUncompressedBlocksUsingSingleByteRead() throws IOException {
        final byte[] input = { 4, 0x22, 0x4d, 0x18, // signature
                0x60, // flag - Version 01, block independent, no block checksum, no content size, no content checksum
                0x70, // block size 4MB
                115, // checksum
                13, 0, 0, (byte) 0x80, // 13 bytes length and uncompressed bit set
                'H', 'e', 'l', 'l', 'o', ',', ' ', 'w', 'o', 'r', 'l', 'd', '!', // content
                0, 0, 0, 0, // empty block marker
        };
        try (FramedLZ4CompressorInputStream a = new FramedLZ4CompressorInputStream(new ByteArrayInputStream(input))) {
            final int h = a.read();
            assertEquals('H', h);
            assertEquals(1, a.getUncompressedCount());
        }
    }

    @Test
    void testRejectsBlocksWithoutChecksum() {
        final byte[] input = { 4, 0x22, 0x4d, 0x18, // signature
                0x70, // flag - Version 01, block independent, with block checksum, no content size, no content checksum
                0x70, // block size 4MB
                114, // checksum
                13, 0, 0, (byte) 0x80, // 13 bytes length and uncompressed bit set
                'H', 'e', 'l', 'l', 'o', ',', ' ', 'w', 'o', 'r', 'l', 'd', '!', // content
        };
        final IOException ex = assertThrows(CompressorException.class, () -> {
            try (InputStream a = new FramedLZ4CompressorInputStream(new ByteArrayInputStream(input))) {
                IOUtils.toByteArray(a);
            }
        }, "expected exception");
        assertTrue(ex.getMessage().contains("block checksum"));
    }

    @Test
    void testRejectsFileWithBadHeaderChecksum() {
        final byte[] input = { 4, 0x22, 0x4d, 0x18, // signature
                0x64, // flag - Version 01, block independent, no block checksum, no content size, with content checksum
                0x70, // block size 4MB
                0, };
        final IOException ex = assertThrows(CompressorException.class, () -> {
            try (InputStream a = new FramedLZ4CompressorInputStream(new ByteArrayInputStream(input))) {
                // do nothing
            }
        }, "expected exception");
        assertTrue(ex.getMessage().contains("header checksum mismatch"));
    }

    @Test
    void testRejectsFileWithInsufficientContentSize() {
        final byte[] input = { 4, 0x22, 0x4d, 0x18, // signature
                0x6C, // flag - Version 01, block independent, no block checksum, with content size, with content checksum
                0x70, // block size 4MB
        };
        final IOException ex = assertThrows(CompressorException.class, () -> {
            try (InputStream a = new FramedLZ4CompressorInputStream(new ByteArrayInputStream(input))) {
                // do nothing
            }
        }, "expected exception");
        assertTrue(ex.getMessage().contains("content size"));
    }

    @Test
    void testRejectsFileWithoutBlockSizeByte() {
        final byte[] input = { 4, 0x22, 0x4d, 0x18, // signature
                0x64, // flag - Version 01, block independent, no block checksum, no content size, with content checksum
        };
        final IOException ex = assertThrows(CompressorException.class, () -> {
            try (InputStream a = new FramedLZ4CompressorInputStream(new ByteArrayInputStream(input))) {
                // do nothing
            }
        }, "expected exception");
        assertTrue(ex.getMessage().contains("BD byte"));
    }

    @Test
    void testRejectsFileWithoutFrameDescriptor() {
        final byte[] input = { 4, 0x22, 0x4d, 0x18 // signature
        };
        final IOException ex = assertThrows(CompressorException.class, () -> {
            try (InputStream a = new FramedLZ4CompressorInputStream(new ByteArrayInputStream(input))) {
                // do nothing
            }
        }, "expected exception");
        assertTrue(ex.getMessage().contains("frame flags"));
    }

    @Test
    void testRejectsFileWithoutHeaderChecksum() {
        final byte[] input = { 4, 0x22, 0x4d, 0x18, // signature
                0x64, // flag - Version 01, block independent, no block checksum, no content size, with content checksum
                0x70, // block size 4MB
        };
        final IOException ex = assertThrows(CompressorException.class, () -> {
            try (InputStream a = new FramedLZ4CompressorInputStream(new ByteArrayInputStream(input))) {
                // do nothing
            }
        }, "expected exception");
        assertTrue(ex.getMessage().contains("header checksum"));
    }

    @Test
    void testRejectsFileWithWrongVersion() {
        final byte[] input = { 4, 0x22, 0x4d, 0x18, // signature
                0x24, // flag - Version 00, block independent, no block checksum, no content size, with content checksum
        };
        final IOException ex = assertThrows(CompressorException.class, () -> {
            try (InputStream a = new FramedLZ4CompressorInputStream(new ByteArrayInputStream(input))) {
                // do nothing
            }
        }, "expected exception");
        assertTrue(ex.getMessage().contains("version"));
    }

    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void testRejectsFrameWithBadBlockChecksumAfterEmptyFrames(final boolean withLeadingPayload) throws IOException {
        final byte[] frame = createFrame(new byte[] { 1, 2, 3 });
        // The block checksum precedes the four-byte end mark and four-byte content checksum.
        frame[frame.length - 9] ^= 1;
        final byte[] input = concatenateWithEmptyFrames(withLeadingPayload ? createFrame(new byte[] { 1 }) : new byte[0], 2, frame);
        final IOException ex = assertThrows(CompressorException.class, () -> {
            try (InputStream in = new FramedLZ4CompressorInputStream(new ByteArrayInputStream(input), true)) {
                IOUtils.toByteArray(in);
            }
        });
        assertTrue(ex.getMessage().contains("block checksum mismatch"));
    }

    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void testRejectsFrameWithBadContentChecksumAfterEmptyFrames(final boolean withLeadingPayload) throws IOException {
        final byte[] frame = createFrame(new byte[] { 1, 2, 3 });
        frame[frame.length - 1] ^= 1;
        final byte[] input = concatenateWithEmptyFrames(withLeadingPayload ? createFrame(new byte[] { 1 }) : new byte[0], 2, frame);
        final IOException ex = assertThrows(CompressorException.class, () -> {
            try (InputStream in = new FramedLZ4CompressorInputStream(new ByteArrayInputStream(input), true)) {
                IOUtils.toByteArray(in);
            }
        });
        assertTrue(ex.getMessage().contains("content checksum mismatch"));
    }

    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void testRejectsFrameWithBadHeaderChecksumAfterEmptyFrames(final boolean withLeadingPayload) throws IOException {
        final byte[] frame = createFrame(new byte[] { 1, 2, 3 });
        // The header checksum follows the signature, flags, and block descriptor.
        frame[6] ^= 1;
        final byte[] input = concatenateWithEmptyFrames(withLeadingPayload ? createFrame(new byte[] { 1 }) : new byte[0], 2, frame);
        final IOException ex = assertThrows(CompressorException.class, () -> {
            try (InputStream in = new FramedLZ4CompressorInputStream(new ByteArrayInputStream(input), true)) {
                IOUtils.toByteArray(in);
            }
        });
        assertTrue(ex.getMessage().contains("header checksum mismatch"));
    }

    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void testRejectsGarbageAfterEmptyFrames(final boolean withLeadingPayload) throws IOException {
        final byte[] input = concatenateWithEmptyFrames(withLeadingPayload ? createFrame(new byte[] { 1 }) : new byte[0], 2, new byte[] { 1, 2, 3, 4 });
        final IOException ex = assertThrows(CompressorException.class, () -> {
            try (InputStream in = new FramedLZ4CompressorInputStream(new ByteArrayInputStream(input), true)) {
                IOUtils.toByteArray(in);
            }
        });
        assertTrue(ex.getMessage().contains("followed by garbage"));
    }

    @Test
    void testRejectsNonLZ4Stream() {
        assertThrows(CompressorException.class, () -> new FramedLZ4CompressorInputStream(newInputStream("bla.tar")));
    }

    @Test
    void testRejectsSkippableFrameFollowedByJunk() {
        final byte[] input = { 4, 0x22, 0x4d, 0x18, // signature
                0x60, // flag - Version 01, block independent, no block checksum, no content size, no content checksum
                0x70, // block size 4MB
                115, // checksum
                13, 0, 0, (byte) 0x80, // 13 bytes length and uncompressed bit set
                'H', 'e', 'l', 'l', 'o', ',', ' ', 'w', 'o', 'r', 'l', 'd', '!', // content
                0, 0, 0, 0, // empty block marker
                0x50, 0x2a, 0x4d, 0x18, // skippable frame signature
                2, 0, 0, 0, // skippable frame has length 2
                1, 2, // content of skippable frame
                1, 0x22, 0x4d, 0x18, // bad signature
        };
        final IOException ex = assertThrows(CompressorException.class, () -> {
            try (InputStream a = new FramedLZ4CompressorInputStream(new ByteArrayInputStream(input), true)) {
                IOUtils.toByteArray(a);
            }
        }, "expected exception");
        assertTrue(ex.getMessage().contains("garbage"));
    }

    @Test
    void testRejectsSkippableFrameFollowedByTooFewBytes() {
        final byte[] input = { 4, 0x22, 0x4d, 0x18, // signature
                0x60, // flag - Version 01, block independent, no block checksum, no content size, no content checksum
                0x70, // block size 4MB
                115, // checksum
                13, 0, 0, (byte) 0x80, // 13 bytes length and uncompressed bit set
                'H', 'e', 'l', 'l', 'o', ',', ' ', 'w', 'o', 'r', 'l', 'd', '!', // content
                0, 0, 0, 0, // empty block marker
                0x52, 0x2a, 0x4d, 0x18, // skippable frame signature
                2, 0, 0, 0, // skippable frame has length 2
                1, 2, // content of skippable frame
                4, // too short for signature
        };
        final IOException ex = assertThrows(CompressorException.class, () -> {
            try (InputStream a = new FramedLZ4CompressorInputStream(new ByteArrayInputStream(input), true)) {
                IOUtils.toByteArray(a);
            }
        }, "expected exception");
        assertTrue(ex.getMessage().contains("garbage"));
    }

    @Test
    void testRejectsSkippableFrameWithBadSignaturePrefix() {
        final byte[] input = { 4, 0x22, 0x4d, 0x18, // signature
                0x60, // flag - Version 01, block independent, no block checksum, no content size, no content checksum
                0x70, // block size 4MB
                115, // checksum
                13, 0, 0, (byte) 0x80, // 13 bytes length and uncompressed bit set
                'H', 'e', 'l', 'l', 'o', ',', ' ', 'w', 'o', 'r', 'l', 'd', '!', // content
                0, 0, 0, 0, // empty block marker
                0x60, 0x2a, 0x4d, 0x18, // broken skippable frame signature
        };
        final IOException ex = assertThrows(CompressorException.class, () -> {
            try (InputStream a = new FramedLZ4CompressorInputStream(new ByteArrayInputStream(input), true)) {
                IOUtils.toByteArray(a);
                fail();
            }
        }, "expected exception");
        assertTrue(ex.getMessage().contains("garbage"));
    }

    @Test
    void testRejectsSkippableFrameWithBadSignatureTrailer() {
        final byte[] input = { 4, 0x22, 0x4d, 0x18, // signature
                0x60, // flag - Version 01, block independent, no block checksum, no content size, no content checksum
                0x70, // block size 4MB
                115, // checksum
                13, 0, 0, (byte) 0x80, // 13 bytes length and uncompressed bit set
                'H', 'e', 'l', 'l', 'o', ',', ' ', 'w', 'o', 'r', 'l', 'd', '!', // content
                0, 0, 0, 0, // empty block marker
                0x51, 0x2a, 0x4d, 0x17, // broken skippable frame signature
        };
        final IOException ex = assertThrows(CompressorException.class, () -> {
            try (InputStream a = new FramedLZ4CompressorInputStream(new ByteArrayInputStream(input), true)) {
                IOUtils.toByteArray(a);
            }
        }, "expected exception");
        assertTrue(ex.getMessage().contains("garbage"));
    }

    @Test
    void testRejectsSkippableFrameWithPrematureEnd() {
        final byte[] input = { 4, 0x22, 0x4d, 0x18, // signature
                0x60, // flag - Version 01, block independent, no block checksum, no content size, no content checksum
                0x70, // block size 4MB
                115, // checksum
                13, 0, 0, (byte) 0x80, // 13 bytes length and uncompressed bit set
                'H', 'e', 'l', 'l', 'o', ',', ' ', 'w', 'o', 'r', 'l', 'd', '!', // content
                0, 0, 0, 0, // empty block marker
                0x50, 0x2a, 0x4d, 0x18, // skippable frame signature
                2, 0, 0, 0, // skippable frame has length 2
                1, // content of skippable frame (should be two bytes)
        };
        final IOException ex = assertThrows(CompressorException.class, () -> {
            try (InputStream a = new FramedLZ4CompressorInputStream(new ByteArrayInputStream(input), true)) {
                IOUtils.toByteArray(a);
            }
        }, "expected exception");
        assertTrue(ex.getMessage().contains("Premature end of stream while skipping frame"));
    }

    @Test
    void testRejectsSkippableFrameWithPrematureEndInLengthBytes() {
        final byte[] input = { 4, 0x22, 0x4d, 0x18, // signature
                0x60, // flag - Version 01, block independent, no block checksum, no content size, no content checksum
                0x70, // block size 4MB
                115, // checksum
                13, 0, 0, (byte) 0x80, // 13 bytes length and uncompressed bit set
                'H', 'e', 'l', 'l', 'o', ',', ' ', 'w', 'o', 'r', 'l', 'd', '!', // content
                0, 0, 0, 0, // empty block marker
                0x55, 0x2a, 0x4d, 0x18, // skippable frame signature
                2, 0, 0, // should be four byte length
        };
        final IOException ex = assertThrows(IOException.class, () -> {
            try (InputStream a = new FramedLZ4CompressorInputStream(new ByteArrayInputStream(input), true)) {
                IOUtils.toByteArray(a);
            }
        }, "expected exception");
        assertTrue(ex.getMessage().contains("Premature end of data"));
    }

    @Test
    void testRejectsStreamsWithBadContentChecksum() {
        final byte[] input = { 4, 0x22, 0x4d, 0x18, // signature
                0x64, // flag - Version 01, block independent, no block checksum, no content size, with content checksum
                0x70, // block size 4MB
                (byte) 185, // checksum
                13, 0, 0, (byte) 0x80, // 13 bytes length and uncompressed bit set
                'H', 'e', 'l', 'l', 'o', ',', ' ', 'w', 'o', 'r', 'l', 'd', '!', // content
                0, 0, 0, 0, // empty block marker
                1, 2, 3, 4, };
        final IOException ex = assertThrows(CompressorException.class, () -> {
            try (InputStream a = new FramedLZ4CompressorInputStream(new ByteArrayInputStream(input))) {
                IOUtils.toByteArray(a);
            }
        }, "expected exception");
        assertTrue(ex.getMessage().contains("content checksum mismatch"));
    }

    @Test
    void testRejectsStreamsWithoutContentChecksum() {
        final byte[] input = { 4, 0x22, 0x4d, 0x18, // signature
                0x64, // flag - Version 01, block independent, no block checksum, no content size, with content checksum
                0x70, // block size 4MB
                (byte) 185, // checksum
                13, 0, 0, (byte) 0x80, // 13 bytes length and uncompressed bit set
                'H', 'e', 'l', 'l', 'o', ',', ' ', 'w', 'o', 'r', 'l', 'd', '!', // content
                0, 0, 0, 0, // empty block marker
        };
        final IOException ex = assertThrows(CompressorException.class, () -> {
            try (InputStream a = new FramedLZ4CompressorInputStream(new ByteArrayInputStream(input))) {
                IOUtils.toByteArray(a);
            }
        }, "expected exception");
        assertTrue(ex.getMessage().contains("content checksum"));
    }

    @Test
    void testRejectsTrailingBytesAfterValidFrame() {
        final byte[] input = { 4, 0x22, 0x4d, 0x18, // signature
                0x60, // flag - Version 01, block independent, no block checksum, no content size, no content checksum
                0x70, // block size 4MB
                115, // checksum
                13, 0, 0, (byte) 0x80, // 13 bytes length and uncompressed bit set
                'H', 'e', 'l', 'l', 'o', ',', ' ', 'w', 'o', 'r', 'l', 'd', '!', // content
                0, 0, 0, 0, // empty block marker
                0x56, 0x2a, 0x4d, // too short for any signature
        };
        final IOException ex = assertThrows(CompressorException.class, () -> {
            try (InputStream a = new FramedLZ4CompressorInputStream(new ByteArrayInputStream(input), true)) {
                IOUtils.toByteArray(a);
            }
        }, "expected exception");
        assertTrue(ex.getMessage().contains("garbage"));
    }

    @ParameterizedTest(name = "withLeadingPayload={0}, truncatedLength={1}")
    @MethodSource("truncatedFrameLengths")
    void testRejectsTruncatedFrameAfterEmptyFrames(final boolean withLeadingPayload, final int length) throws IOException {
        final byte[] frame = createFrame(new byte[] { 1, 2, 3 });
        final byte[] firstFrame = withLeadingPayload ? createFrame(new byte[] { 1 }) : new byte[0];
        final byte[] input = concatenateWithEmptyFrames(firstFrame, 2, Arrays.copyOf(frame, length));
        assertThrows(IOException.class, () -> {
            try (InputStream in = new FramedLZ4CompressorInputStream(new ByteArrayInputStream(input), true)) {
                IOUtils.toByteArray(in);
            }
        });
    }

    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void testRejectsTruncatedUncompressedBlock(final boolean singleByteReads) throws IOException {
        final byte[] input = { 4, 0x22, 0x4d, 0x18, // signature
                0x60, // version 01, independent blocks, no checksums or content size
                0x70, // block size 4MB
                115, // header checksum
                1, 0, 0, (byte) 0x80, 'a', // uncompressed block
                3, 0, 0, (byte) 0x80, // second uncompressed block, missing all three data bytes
        };
        try (InputStream in = new FramedLZ4CompressorInputStream(new ByteArrayInputStream(input))) {
            assertEquals('a', in.read());
            assertThrows(IOException.class, () -> {
                if (singleByteReads) {
                    in.read();
                } else {
                    in.read(new byte[3]);
                }
            });
        }
    }

    @Test
    void testSingleByteReadConsistentlyReturnsMinusOneAtEof() throws IOException {
        final File input = getFile("bla.tar.lz4");
        try (InputStream is = Files.newInputStream(input.toPath());
                FramedLZ4CompressorInputStream in = new FramedLZ4CompressorInputStream(is);) {
            IOUtils.toByteArray(in);
            assertEquals(-1, in.read());
            assertEquals(-1, in.read());
        }
    }

    @Test
    void testSkipsOverSkippableFrames() throws IOException {
        final byte[] input = { 4, 0x22, 0x4d, 0x18, // signature
                0x60, // flag - Version 01, block independent, no block checksum, no content size, no content checksum
                0x70, // block size 4MB
                115, // checksum
                13, 0, 0, (byte) 0x80, // 13 bytes length and uncompressed bit set
                'H', 'e', 'l', 'l', 'o', ',', ' ', 'w', 'o', 'r', 'l', 'd', '!', // content
                0, 0, 0, 0, // empty block marker
                0x5f, 0x2a, 0x4d, 0x18, // skippable frame signature
                2, 0, 0, 0, // skippable frame has length 2
                1, 2, // content of skippable frame
                4, 0x22, 0x4d, 0x18, // signature
                0x60, // flag - Version 01, block independent, no block checksum, no content size, no content checksum
                0x70, // block size 4MB
                115, // checksum
                1, 0, 0, (byte) 0x80, // 1 bytes length and uncompressed bit set
                '!', // content
                0, 0, 0, 0, // empty block marker
        };
        try (InputStream a = new FramedLZ4CompressorInputStream(new ByteArrayInputStream(input), true)) {
            final byte[] actual = IOUtils.toByteArray(a);
            assertArrayEquals(new byte[] { 'H', 'e', 'l', 'l', 'o', ',', ' ', 'w', 'o', 'r', 'l', 'd', '!', '!' }, actual);
        }
    }

    @Test
    void testSkipsOverTrailingSkippableFrames() throws IOException {
        final byte[] input = { 4, 0x22, 0x4d, 0x18, // signature
                0x60, // flag - Version 01, block independent, no block checksum, no content size, no content checksum
                0x70, // block size 4MB
                115, // checksum
                13, 0, 0, (byte) 0x80, // 13 bytes length and uncompressed bit set
                'H', 'e', 'l', 'l', 'o', ',', ' ', 'w', 'o', 'r', 'l', 'd', '!', // content
                0, 0, 0, 0, // empty block marker
                0x51, 0x2a, 0x4d, 0x18, // skippable frame signature
                2, 0, 0, 0, // skippable frame has length 2
                1, 2, // content of skippable frame
        };
        try (InputStream a = new FramedLZ4CompressorInputStream(new ByteArrayInputStream(input), true)) {
            final byte[] actual = IOUtils.toByteArray(a);
            assertArrayEquals(new byte[] { 'H', 'e', 'l', 'l', 'o', ',', ' ', 'w', 'o', 'r', 'l', 'd', '!' }, actual);
        }
    }

}
