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
package org.apache.commons.compress.compressors;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;

import org.apache.commons.compress.AbstractTest;
import org.apache.commons.compress.MemoryLimitException;
import org.apache.commons.compress.compressors.lzma.LZMACompressorInputStream;
import org.apache.commons.compress.compressors.pack200.Pack200CompressorInputStream;
import org.apache.commons.compress.compressors.xz.XZCompressorInputStream;
import org.apache.commons.io.IOUtils;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * Tests shared memory-limit configuration through the concrete compressor builders.
 */
class AbstractCompressorBuilderTest extends AbstractTest {

    /**
     * Uses the base builder's default configuration.
     */
    private static class CustomBuilder extends AbstractCompressorBuilder<CompressorInputStream, CustomBuilder> {

        @Override
        public CompressorInputStream get() {
            throw new UnsupportedOperationException();
        }
    }

    private enum Format {

        LZMA("bla.tar.lzma"), PACK200("bla.pack"), XZ("bla.tar.xz"), XZ_CONCATENATED("bla.tar.xz");

        private final String resource;

        Format(final String resource) {
            this.resource = resource;
        }
    }

    private AbstractCompressorBuilder<? extends CompressorInputStream, ?> builder(final Format format) throws IOException {
        final byte[] packed = Files.readAllBytes(getPath(format.resource));
        switch (format) {
        case LZMA:
            return LZMACompressorInputStream.builder().setByteArray(packed);
        case PACK200:
            return Pack200CompressorInputStream.builder().setByteArray(packed);
        default:
            return XZCompressorInputStream.builder().setByteArray(packed).setDecompressConcatenated(format == Format.XZ_CONCATENATED);
        }
    }

    private byte[] decompress(final AbstractCompressorBuilder<? extends CompressorInputStream, ?> builder) throws IOException {
        try (InputStream input = builder.get()) {
            return IOUtils.toByteArray(input);
        }
    }

    @Test
    void testCustomBuilderRetainsUnlimitedDefault() {
        assertEquals(-1, new CustomBuilder().getMemoryLimitKiB());
    }

    @ParameterizedTest
    @EnumSource(value = Format.class, names = { "LZMA", "XZ", "XZ_CONCATENATED" })
    void testMemoryLimitBoundary(final Format format) throws IOException {
        final AbstractCompressorBuilder<? extends CompressorInputStream, ?> builder = builder(format);
        final byte[] expected = decompress(builder);
        builder.setMemoryLimitKiB(0);
        final MemoryLimitException exception = assertThrows(MemoryLimitException.class, () -> decompress(builder));
        final int requiredKiB = Math.toIntExact(exception.getMemoryNeededInKb());
        builder.setMemoryLimitKiB(requiredKiB);
        assertArrayEquals(expected, decompress(builder));
        builder.setMemoryLimitKiB(requiredKiB - 1);
        assertThrows(MemoryLimitException.class, () -> decompress(builder));
    }

    @ParameterizedTest
    @EnumSource(Format.class)
    void testMemoryLimit(final Format format) throws IOException {
        final AbstractCompressorBuilder<? extends CompressorInputStream, ?> builder = builder(format);
        assertEquals(CompressorStreamFactory.DEFAULT_MEMORY_LIMIT_KIB, builder.getMemoryLimitKiB());
        final byte[] expected = decompress(builder);
        assertTrue(expected.length > 0);
        assertSame(builder, builder.setMemoryLimitKiB(0));
        final MemoryLimitException exception = assertThrows(MemoryLimitException.class, () -> decompress(builder));
        assertEquals(0, exception.getMemoryLimitInKb());
        assertSame(builder, builder.setMemoryLimitKiB(100_000));
        assertEquals(100_000, builder.getMemoryLimitKiB());
        assertArrayEquals(expected, decompress(builder));
        assertSame(builder, builder.setMemoryLimitKb(102_400));
        assertEquals(100_000, builder.getMemoryLimitKiB());
        assertArrayEquals(expected, decompress(builder));
        assertSame(builder, builder.setMemoryLimitKiB(-1));
        assertArrayEquals(expected, decompress(builder));
    }

}
