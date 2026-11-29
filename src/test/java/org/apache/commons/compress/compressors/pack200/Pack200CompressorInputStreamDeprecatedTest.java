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

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collections;
import java.util.Map;
import java.util.jar.JarEntry;
import java.util.jar.JarInputStream;
import java.util.jar.JarOutputStream;
import java.util.stream.Stream;

import org.apache.commons.compress.AbstractTest;
import org.apache.commons.compress.harmony.unpack200.Pack200UnpackerAdapter;
import org.apache.commons.io.IOUtils;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junitpioneer.jupiter.SetSystemProperty;

/**
 * Tests the deprecated {@link Pack200CompressorInputStream} constructors.
 */
@Tag("deprecated")
@SetSystemProperty(key = "java.util.jar.Pack200.Unpacker",
        value = "org.apache.commons.compress.compressors.pack200.Pack200CompressorInputStreamDeprecatedTest$PropertyRecordingUnpacker")
public class Pack200CompressorInputStreamDeprecatedTest extends AbstractTest {

    /**
     * Includes the configured property in the output so constructor property forwarding can be verified.
     */
    public static class PropertyRecordingUnpacker extends Pack200UnpackerAdapter {

        @Override
        public void unpack(final InputStream in, final JarOutputStream out) throws IOException {
            final JarEntry entry = new JarEntry("test.properties");
            entry.setTime(0);
            out.putNextEntry(entry);
            out.write(properties().getOrDefault("test.property", "default").getBytes(UTF_8));
            out.closeEntry();
            super.unpack(in, out);
        }
    }

    /**
     * Tracks whether the decompressor closes its input stream.
     */
    private static class CloseTrackingInputStream extends ByteArrayInputStream {

        private boolean closed;

        CloseTrackingInputStream() throws IOException {
            super(Files.readAllBytes(getFile("bla.pack").toPath()));
        }

        @Override
        public void close() throws IOException {
            closed = true;
            super.close();
        }
    }

    static Stream<Map<String, String>> properties() {
        return Stream.of(null, Collections.singletonMap("test.property", "value"));
    }

    static Stream<Arguments> strategiesAndProperties() {
        return Arrays.stream(Pack200Strategy.values()).flatMap(strategy -> properties().map(properties -> Arguments.of(strategy, properties)));
    }

    private void assertUnpacked(final Pack200CompressorInputStream actual, final Pack200Strategy strategy, final Map<String, String> properties)
            throws IOException {
        try (Pack200CompressorInputStream expected = Pack200CompressorInputStream.builder().setFile(getFile("bla.pack")).setStrategy(strategy)
                .setProperties(properties).get()) {
            assertEquals(strategy == Pack200Strategy.IN_MEMORY, actual.markSupported());
            final byte[] actualBytes = IOUtils.toByteArray(actual);
            assertArrayEquals(IOUtils.toByteArray(expected), actualBytes);
            try (JarInputStream jar = new JarInputStream(new ByteArrayInputStream(actualBytes))) {
                assertEquals("test.properties", jar.getNextJarEntry().getName());
                assertEquals(properties == null ? "default" : properties.get("test.property"), IOUtils.toString(jar, UTF_8));
            }
        }
    }

    @ParameterizedTest
    @MethodSource("properties")
    void testFileProperties(final Map<String, String> properties) throws IOException {
        try (Pack200CompressorInputStream actual = new Pack200CompressorInputStream(getFile("bla.pack"), properties)) {
            assertUnpacked(actual, Pack200Strategy.IN_MEMORY, properties);
        }
    }

    @ParameterizedTest
    @EnumSource(Pack200Strategy.class)
    void testFileStrategy(final Pack200Strategy strategy) throws IOException {
        try (Pack200CompressorInputStream actual = new Pack200CompressorInputStream(getFile("bla.pack"), strategy)) {
            assertUnpacked(actual, strategy, null);
        }
    }

    @ParameterizedTest
    @MethodSource("strategiesAndProperties")
    void testFileStrategyProperties(final Pack200Strategy strategy, final Map<String, String> properties) throws IOException {
        try (Pack200CompressorInputStream actual = new Pack200CompressorInputStream(getFile("bla.pack"), strategy, properties)) {
            assertUnpacked(actual, strategy, properties);
        }
    }

    @ParameterizedTest
    @MethodSource("properties")
    void testInputStreamProperties(final Map<String, String> properties) throws IOException {
        try (CloseTrackingInputStream input = new CloseTrackingInputStream()) {
            try (Pack200CompressorInputStream actual = new Pack200CompressorInputStream(input, properties)) {
                assertFalse(input.closed);
                assertUnpacked(actual, Pack200Strategy.IN_MEMORY, properties);
            }
            assertTrue(input.closed);
        }
    }

    @ParameterizedTest
    @EnumSource(Pack200Strategy.class)
    void testInputStreamStrategy(final Pack200Strategy strategy) throws IOException {
        try (CloseTrackingInputStream input = new CloseTrackingInputStream()) {
            try (Pack200CompressorInputStream actual = new Pack200CompressorInputStream(input, strategy)) {
                assertFalse(input.closed);
                assertUnpacked(actual, strategy, null);
            }
            assertTrue(input.closed);
        }
    }

    @ParameterizedTest
    @MethodSource("strategiesAndProperties")
    void testInputStreamStrategyProperties(final Pack200Strategy strategy, final Map<String, String> properties) throws IOException {
        try (CloseTrackingInputStream input = new CloseTrackingInputStream()) {
            try (Pack200CompressorInputStream actual = new Pack200CompressorInputStream(input, strategy, properties)) {
                assertFalse(input.closed);
                assertUnpacked(actual, strategy, properties);
            }
            assertTrue(input.closed);
        }
    }
}
