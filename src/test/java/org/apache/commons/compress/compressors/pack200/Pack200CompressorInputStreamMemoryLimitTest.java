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

package org.apache.commons.compress.compressors.pack200;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.util.Collections;
import java.util.concurrent.atomic.AtomicBoolean;

import org.apache.commons.compress.AbstractTest;
import org.apache.commons.compress.MemoryLimitException;
import org.apache.commons.compress.compressors.CompressorException;
import org.apache.commons.compress.compressors.CompressorStreamFactory;
import org.apache.commons.io.IOUtils;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Tests the Pack200 in-memory cache limit.
 */
class Pack200CompressorInputStreamMemoryLimitTest extends AbstractTest {

    private enum Origin {
        FILE, PATH, BYTE_ARRAY, INPUT_STREAM
    }

    private Pack200CompressorInputStream.Builder builder(final Origin origin) throws IOException {
        final File file = getFile("bla.pack");
        final Pack200CompressorInputStream.Builder builder = Pack200CompressorInputStream.builder();
        switch (origin) {
        case FILE:
            return builder.setFile(file);
        case PATH:
            return builder.setPath(file.toPath());
        case BYTE_ARRAY:
            return builder.setByteArray(Files.readAllBytes(file.toPath()));
        default:
            return builder.setInputStream(new ByteArrayInputStream(Files.readAllBytes(file.toPath())));
        }
    }

    private byte[] unpackedBytes() throws IOException {
        try (InputStream input = Pack200CompressorInputStream.builder().setFile(getFile("bla.pack")).get()) {
            return IOUtils.toByteArray(input);
        }
    }

    @ParameterizedTest
    @EnumSource(Origin.class)
    void testCacheLimit(final Origin origin) throws IOException {
        final byte[] expected = unpackedBytes();
        final int requiredKiB = (expected.length + 1023) / 1024;
        try (InputStream input = builder(origin).setProperties(Collections.singletonMap("test.property", "value")).setMemoryLimitKiB(requiredKiB).get()) {
            assertArrayEquals(expected, IOUtils.toByteArray(input));
        }
        final MemoryLimitException exception = assertThrows(MemoryLimitException.class, () -> builder(origin).setMemoryLimitKiB(requiredKiB - 1).get());
        assertEquals(requiredKiB, exception.getMemoryNeededInKb());
        assertEquals(requiredKiB - 1, exception.getMemoryLimitInKb());
    }

    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void testFactoryLimit(final boolean autoDetect) throws Exception {
        final byte[] packed = Files.readAllBytes(getFile("bla.pack").toPath());
        final byte[] expected = unpackedBytes();
        final int requiredKiB = (expected.length + 1023) / 1024;
        final CompressorStreamFactory limited = new CompressorStreamFactory(false, requiredKiB - 1);
        final CompressorException exception = assertThrows(CompressorException.class, () -> {
            try (InputStream source = new ByteArrayInputStream(packed);
                    InputStream input = autoDetect ? limited.createCompressorInputStream(source)
                            : limited.createCompressorInputStream(CompressorStreamFactory.PACK200, source)) {
                input.read();
            }
        });
        final MemoryLimitException cause = assertInstanceOf(MemoryLimitException.class, exception.getCause());
        assertEquals(requiredKiB - 1, cause.getMemoryLimitInKb());
        for (final int limit : new int[] { -1, requiredKiB, Integer.MAX_VALUE }) {
            final CompressorStreamFactory factory = new CompressorStreamFactory(false, limit);
            try (InputStream source = new ByteArrayInputStream(packed);
                    InputStream input = autoDetect ? factory.createCompressorInputStream(source)
                            : factory.createCompressorInputStream(CompressorStreamFactory.PACK200, source)) {
                assertArrayEquals(expected, IOUtils.toByteArray(input));
            }
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void testLimitFailureClosesInput(final boolean failOnClose) throws IOException {
        final AtomicBoolean closed = new AtomicBoolean();
        final InputStream source = new ByteArrayInputStream(Files.readAllBytes(getFile("bla.pack").toPath())) {
            @Override
            public void close() throws IOException {
                closed.set(true);
                if (failOnClose) {
                    throw new IOException("Test close failure");
                }
                super.close();
            }
        };
        assertThrows(MemoryLimitException.class, () -> Pack200CompressorInputStream.builder().setInputStream(source).setMemoryLimitKiB(0).get());
        assertTrue(closed.get());
    }

    @Test
    void testResetLimitToUnlimited() throws IOException {
        final Pack200CompressorInputStream.Builder builder = builder(Origin.FILE).setMemoryLimitKiB(0);
        assertThrows(MemoryLimitException.class, builder::get);
        try (InputStream input = builder.setMemoryLimitKiB(-1).get()) {
            assertArrayEquals(unpackedBytes(), IOUtils.toByteArray(input));
        }
    }

    @Test
    void testTempFileIgnoresLimit() throws IOException {
        try (InputStream input = builder(Origin.FILE).setStrategy(Pack200Strategy.TEMP_FILE).setMemoryLimitKiB(0).get()) {
            assertArrayEquals(unpackedBytes(), IOUtils.toByteArray(input));
        }
    }

    @ParameterizedTest
    @ValueSource(ints = { -1, -2, Integer.MIN_VALUE, Integer.MAX_VALUE })
    void testUnrestrictiveLimits(final int limit) throws IOException {
        try (InputStream input = builder(Origin.FILE).setMemoryLimitKiB(limit).get()) {
            assertArrayEquals(unpackedBytes(), IOUtils.toByteArray(input));
        }
    }

    @ParameterizedTest
    @EnumSource(Origin.class)
    void testZeroLimit(final Origin origin) {
        final MemoryLimitException exception = assertThrows(MemoryLimitException.class, () -> builder(origin).setMemoryLimitKiB(0).get());
        assertEquals(0, exception.getMemoryLimitInKb());
    }
}
