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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.util.Collections;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.jar.JarOutputStream;

import org.apache.commons.compress.AbstractTest;
import org.apache.commons.compress.harmony.unpack200.Pack200UnpackerAdapter;
import org.apache.commons.io.IOUtils;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junitpioneer.jupiter.SetSystemProperty;

/**
 * Tests {@link Pack200CompressorInputStream.Builder}.
 */
public class Pack200CompressorInputStreamBuilderTest extends AbstractTest {

    /**
     * Checks that properties are available to the unpacker before unpacking begins.
     */
    public static class PropertyCheckingUnpacker extends Pack200UnpackerAdapter {

        @Override
        public void unpack(final InputStream in, final JarOutputStream out) throws IOException {
            assertEquals("value", properties().get("test.property"));
            super.unpack(in, out);
        }
    }

    private void assertUnpacked(final Pack200CompressorInputStream.Builder builder) throws IOException {
        try (InputStream expected = new Pack200CompressorInputStream(getFile("bla.pack")); InputStream actual = builder.get()) {
            assertArrayEquals(IOUtils.toByteArray(expected), IOUtils.toByteArray(actual));
        }
    }

    @Test
    void testBuilderDefaults() throws IOException {
        assertUnpacked(new Pack200CompressorInputStream.Builder().setFile(getFile("bla.pack")));
    }

    @Test
    void testBuilderInputStreamClose() throws IOException {
        final AtomicBoolean closed = new AtomicBoolean();
        final InputStream input = new ByteArrayInputStream(Files.readAllBytes(getFile("bla.pack").toPath())) {
            @Override
            public void close() throws IOException {
                closed.set(true);
                super.close();
            }
        };
        try (Pack200CompressorInputStream unpacked = Pack200CompressorInputStream.builder().setInputStream(input).get()) {
            assertFalse(closed.get());
            assertTrue(unpacked.read() >= 0);
        }
        assertTrue(closed.get());
    }

    @Test
    void testBuilderNoOrigin() {
        assertThrows(IllegalStateException.class, () -> Pack200CompressorInputStream.builder().get());
    }

    @Test
    void testBuilderNullProperties() throws IOException {
        assertUnpacked(Pack200CompressorInputStream.builder().setFile(getFile("bla.pack"))
                .setProperties(Collections.singletonMap("test.property", "value")).setProperties(null));
    }

    @Test
    void testBuilderNullStrategy() {
        assertThrows(NullPointerException.class, () -> Pack200CompressorInputStream.builder().setStrategy(null));
    }

    @Test
    void testBuilderOpenOptions() throws IOException {
        assertUnpacked(Pack200CompressorInputStream.builder().setFile(getFile("bla.pack")).setOpenOptions(StandardOpenOption.READ));
    }

    @ParameterizedTest
    @EnumSource(Pack200Strategy.class)
    void testBuilderOrigins(final Pack200Strategy strategy) throws IOException {
        final File file = getFile("bla.pack");
        final byte[] bytes = Files.readAllBytes(file.toPath());
        assertUnpacked(Pack200CompressorInputStream.builder().setFile(file).setStrategy(strategy));
        assertUnpacked(Pack200CompressorInputStream.builder().setPath(file.toPath()).setStrategy(strategy));
        assertUnpacked(Pack200CompressorInputStream.builder().setByteArray(bytes).setStrategy(strategy));
        assertUnpacked(Pack200CompressorInputStream.builder().setInputStream(new ByteArrayInputStream(bytes)).setStrategy(strategy));
    }

    @Test
    @SetSystemProperty(key = "java.util.jar.Pack200.Unpacker",
            value = "org.apache.commons.compress.compressors.pack200.Pack200CompressorInputStreamBuilderTest$PropertyCheckingUnpacker")
    void testBuilderProperties() throws IOException {
        final File file = getFile("bla.pack");
        try (InputStream unpacked = Pack200CompressorInputStream.builder().setFile(file)
                .setProperties(Collections.singletonMap("test.property", "value")).get()) {
            assertTrue(unpacked.read() >= 0);
        }
        try (InputStream unpacked = Pack200CompressorInputStream.builder().setByteArray(Files.readAllBytes(file.toPath()))
                .setProperties(Collections.singletonMap("test.property", "value")).get()) {
            assertTrue(unpacked.read() >= 0);
        }
    }
}
