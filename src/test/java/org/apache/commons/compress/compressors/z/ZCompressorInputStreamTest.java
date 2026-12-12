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
package org.apache.commons.compress.compressors.z;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.SequenceInputStream;
import java.nio.file.Files;
import java.util.Collections;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import org.apache.commons.compress.AbstractTest;
import org.apache.commons.compress.CompressException;
import org.apache.commons.compress.MemoryLimitException;
import org.apache.commons.compress.compressors.CompressorException;
import org.apache.commons.io.IOUtils;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Tests for class {@link ZCompressorInputStream}.
 *
 * @see ZCompressorInputStream
 */
class ZCompressorInputStreamTest {

    @Test
    void testFailsToCreateZCompressorInputStreamAndThrowsIOException() throws IOException {
        try (SequenceInputStream sequenceInputStream = new SequenceInputStream(Collections.emptyEnumeration())) {
            assertThrows(CompressorException.class, () -> new ZCompressorInputStream(sequenceInputStream));
        }
    }

    @Test
    void testInvalidMaxCodeSize() throws IOException {
        final byte[] bytes = AbstractTest.readAllBytes("bla.tar.Z");

        // @formatter:off
        final IntStream[] invalid = {
            IntStream.range(Byte.MIN_VALUE, -120),
            IntStream.range(-97, -88),
            IntStream.range(-65, -56),
            IntStream.range(-33, -24),
            IntStream.range(-1, 8),
            IntStream.range(31, 40),
            IntStream.range(63, 72),
            IntStream.range(95, 104),
            IntStream.range(127, 127)
            };
        // @formatter:on

        Stream.of(invalid).forEach(ints -> ints.forEach(i -> {
            bytes[2] = (byte) i;
            assertThrows(CompressException.class, () -> new ZCompressorInputStream(new ByteArrayInputStream(bytes), 1024 * 1024), () -> "value=" + i);
        }));
    }

    @ParameterizedTest
    @ValueSource(ints = { 0, 8, 17 })
    void testUnsupportedCodeSizes(final int codeSize) {
        // Even if validation regresses, the largest table here is only 768 KiB.
        for (final int blockMode : new int[] { 0, 0x80 }) {
            final byte[] header = { 0x1f, (byte) 0x9d, (byte) (blockMode | codeSize) };
            for (final int limit : new int[] { -1, 0, Integer.MAX_VALUE }) {
                assertThrows(CompressorException.class, () -> new ZCompressorInputStream(new ByteArrayInputStream(header), limit));
            }
        }
    }

    @ParameterizedTest
    @ValueSource(ints = { 9, 16 })
    void testSupportedCodeSizesAndMemoryLimit(final int codeSize) throws IOException {
        final int requiredKiB = (1 << codeSize) * 6 / 1024;
        for (final int blockMode : new int[] { 0, 0x80 }) {
            final byte[] header = { 0x1f, (byte) 0x9d, (byte) (blockMode | codeSize) };
            final MemoryLimitException exception = assertThrows(MemoryLimitException.class,
                    () -> new ZCompressorInputStream(new ByteArrayInputStream(header), requiredKiB - 1));
            assertEquals(requiredKiB, exception.getMemoryNeededInKb());
            assertEquals(requiredKiB - 1, exception.getMemoryLimitInKb());
            for (final int limit : new int[] { -1, -2, requiredKiB, Integer.MAX_VALUE }) {
                try (InputStream input = new ZCompressorInputStream(new ByteArrayInputStream(header), limit)) {
                    assertEquals(-1, input.read());
                }
            }
        }
    }

    @Test
    void testUnlimitedDecompression() throws IOException {
        final byte[] packed = AbstractTest.readAllBytes("bla.tar.Z");
        try (InputStream defaults = new ZCompressorInputStream(new ByteArrayInputStream(packed));
                InputStream unlimited = new ZCompressorInputStream(new ByteArrayInputStream(packed), -1)) {
            assertArrayEquals(IOUtils.toByteArray(defaults), IOUtils.toByteArray(unlimited));
        }
    }

    @Test
    void testMultiByteReadConsistentlyReturnsMinusOneAtEof() throws IOException {
        final File input = AbstractTest.getFile("bla.tar.Z");
        final byte[] buf = new byte[2];
        try (InputStream is = Files.newInputStream(input.toPath());
                ZCompressorInputStream in = new ZCompressorInputStream(is)) {
            IOUtils.toByteArray(in);
            assertEquals(-1, in.read(buf));
            assertEquals(-1, in.read(buf));
        }
    }

    @Test
    void testSingleByteReadConsistentlyReturnsMinusOneAtEof() throws IOException {
        final File input = AbstractTest.getFile("bla.tar.Z");
        try (InputStream is = Files.newInputStream(input.toPath());
                ZCompressorInputStream in = new ZCompressorInputStream(is)) {
            IOUtils.toByteArray(in);
            assertEquals(-1, in.read());
            assertEquals(-1, in.read());
        }
    }

}
