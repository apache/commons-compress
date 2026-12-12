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
package org.apache.commons.compress.harmony.unpack200;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.jar.JarOutputStream;
import java.util.stream.Stream;

import org.apache.commons.compress.AbstractTempDirTest;
import org.apache.commons.compress.harmony.pack200.Codec;
import org.apache.commons.compress.harmony.pack200.Pack200Exception;
import org.apache.commons.compress.harmony.pack200.PackingOptions;
import org.apache.commons.compress.java.util.jar.Pack200;
import org.apache.commons.io.IOUtils;
import org.apache.commons.io.input.BoundedInputStream;
import org.apache.commons.io.output.NullOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Tests preservation of input bounds and decoding of GZIP input whose inflated length is unknown.
 */
class ArchiveBoundsTest extends AbstractTempDirTest {

    /**
     * Input paths with different buffering and bound information.
     */
    private enum InputType {
        FILE, ARCHIVE_FILE, STREAM, BOUNDED, NON_MARKING, NON_MARKING_BOUNDED
    }

    private static final int RESOURCE_SIZE = 256 * 1024;

    /**
     * Creates a small truncated segment whose UTF-8 count exceeds the remaining input.
     *
     * @return The malformed segment.
     * @throws IOException if encoding fails.
     */
    private static byte[] malformedPack() throws IOException {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(new byte[] { (byte) 0xca, (byte) 0xfe, (byte) 0xd0, 0x0d });
        // Version, options, UTF-8 count, remaining constant pool counts, and class counts.
        out.write(Codec.UNSIGNED5.encode(new int[] { 7, 150, 0, 64, 0, 0, 0, 0, 0, 0, 0, 0, 0, 52, 0 }));
        out.write(0); // First cp_Utf8_prefix value, followed by missing band data.
        return out.toByteArray();
    }

    /**
     * Supplies each entry path for both plain and GZIP input.
     *
     * @return The input combinations.
     */
    static Stream<Arguments> unpackInputs() {
        return Arrays.stream(InputType.values()).flatMap(type -> Stream.of(Arguments.of(type, false), Arguments.of(type, true)));
    }

    /**
     * Checks every resource name and byte, including the number of output entries.
     *
     * @param output The unpacked JAR.
     * @param count The expected entry count.
     * @throws IOException if reading fails.
     */
    private void assertResources(final Path output, final int count) throws IOException {
        try (JarFile jar = new JarFile(output.toFile())) {
            assertEquals(count, jar.size());
            final byte[] expected = new byte[RESOURCE_SIZE];
            for (int i = 0; i < count; i++) {
                final String name = "resource-" + i + ".txt";
                final JarEntry entry = jar.getJarEntry(name);
                assertNotNull(entry, name);
                Arrays.fill(expected, (byte) ('A' + i % 26));
                try (InputStream in = jar.getInputStream(entry)) {
                    assertArrayEquals(expected, IOUtils.toByteArray(in), name);
                }
            }
        }
    }

    /**
     * Packs repetitive resources with the project's own packer.
     *
     * @param gzip Whether to wrap the Pack200 output in GZIP.
     * @param count The number of resources.
     * @return The packed file.
     * @throws IOException if packing fails.
     */
    private Path packResources(final boolean gzip, final int count) throws IOException {
        final Path jarPath = createTempPath("resources", ".jar");
        try (JarOutputStream jar = new JarOutputStream(Files.newOutputStream(jarPath))) {
            final byte[] data = new byte[RESOURCE_SIZE];
            for (int i = 0; i < count; i++) {
                final JarEntry entry = new JarEntry("resource-" + i + ".txt");
                entry.setTime(0);
                jar.putNextEntry(entry);
                Arrays.fill(data, (byte) ('A' + i % 26));
                jar.write(data);
                jar.closeEntry();
            }
        }
        final Path packed = createTempPath("resources", gzip ? ".pack.gz" : ".pack");
        final PackingOptions options = new PackingOptions();
        options.setGzip(gzip);
        try (JarFile jar = new JarFile(jarPath.toFile()); OutputStream out = Files.newOutputStream(packed)) {
            new org.apache.commons.compress.harmony.pack200.Archive(jar, out, options).pack();
        }
        return packed;
    }

    @ParameterizedTest
    @ValueSource(ints = { 0, 64 })
    void testBoundedNonMarkingStreamRejectsBandBeyondRemainingInput(final int prefixLength) throws IOException {
        final byte[] malformed = malformedPack();
        final byte[] data = new byte[prefixLength + malformed.length];
        System.arraycopy(malformed, 0, data, prefixLength, malformed.length);
        try (InputStream source = new ByteArrayInputStream(data) {
            @Override
            public boolean markSupported() {
                return false;
            }
        }; BoundedInputStream in = BoundedInputStream.builder().setInputStream(source).setMaxCount(data.length).get();
                JarOutputStream out = new JarOutputStream(NullOutputStream.INSTANCE)) {
            IOUtils.skipFully(in, prefixLength);
            final Pack200Exception exception = assertThrows(Pack200Exception.class, () -> new Archive(in, out).unpack());
            assertTrue(exception.getMessage().contains("Can't read beyond end of stream"));
        }
    }

    @Test
    void testFileRejectsBandBeyondInputSize() throws IOException {
        final Path input = createTempPath("truncated", ".pack");
        Files.write(input, malformedPack());
        try (JarOutputStream out = new JarOutputStream(NullOutputStream.INSTANCE)) {
            final Pack200Exception exception = assertThrows(Pack200Exception.class, () -> Pack200.newUnpacker().unpack(input.toFile(), out));
            assertTrue(exception.getMessage().contains("Can't read beyond end of stream"));
        }
    }

    @ParameterizedTest
    @EnumSource(InputType.class)
    void testHighlyCompressibleGzipResources(final InputType type) throws IOException {
        // 20 MiB of valid resources exceeds both the rejected 16 MiB floor and 100:1 ratio.
        final int count = 80;
        final Path packed = packResources(true, count);
        assertTrue((long) RESOURCE_SIZE * count > 100 * Files.size(packed));
        final Path output = createTempPath("inflated", ".jar");
        unpack(packed, output, type);
        assertResources(output, count);
    }

    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void testPartiallyReadBoundedStream(final boolean gzip) throws IOException {
        final Path packed = packResources(gzip, 8);
        final byte[] contents = Files.readAllBytes(packed);
        final int prefixLength = 64;
        final byte[] data = new byte[prefixLength + contents.length];
        System.arraycopy(contents, 0, data, prefixLength, contents.length);
        final AtomicBoolean closed = new AtomicBoolean();
        final Path output = createTempPath("partial", ".jar");
        try (InputStream source = new ByteArrayInputStream(data) {
            @Override
            public void close() throws IOException {
                closed.set(true);
                super.close();
            }

            @Override
            public boolean markSupported() {
                return false;
            }
        }; BoundedInputStream in = BoundedInputStream.builder().setInputStream(source).setMaxCount(data.length).get();
                JarOutputStream out = new JarOutputStream(Files.newOutputStream(output))) {
            IOUtils.skipFully(in, prefixLength);
            new Archive(in, out).unpack();
            assertFalse(closed.get(), "Unpacking must leave the caller's input open");
            assertEquals(data.length, in.getCount());
        }
        assertTrue(closed.get());
        assertResources(output, 8);
    }

    @ParameterizedTest
    @MethodSource("unpackInputs")
    void testUnpackResources(final InputType type, final boolean gzip) throws IOException {
        final Path packed = packResources(gzip, 8);
        final Path output = createTempPath("unpacked", ".jar");
        unpack(packed, output, type);
        assertResources(output, 8);
    }

    /**
     * Unpacks a file through the selected entry path.
     *
     * @param packed The packed file.
     * @param output The destination JAR.
     * @param type The entry path.
     * @throws IOException if unpacking fails.
     */
    private void unpack(final Path packed, final Path output, final InputType type) throws IOException {
        if (type == InputType.ARCHIVE_FILE) {
            new Archive(packed.toString(), output.toString()).unpack();
            return;
        }
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(output))) {
            if (type == InputType.FILE) {
                Pack200.newUnpacker().unpack(packed.toFile(), out);
            } else {
                final byte[] data = Files.readAllBytes(packed);
                try (InputStream source = new ByteArrayInputStream(data) {
                    @Override
                    public boolean markSupported() {
                        return type != InputType.NON_MARKING && type != InputType.NON_MARKING_BOUNDED;
                    }
                }; InputStream in = type == InputType.BOUNDED || type == InputType.NON_MARKING_BOUNDED
                        ? BoundedInputStream.builder().setInputStream(source).setMaxCount(data.length).get() : source) {
                    Pack200.newUnpacker().unpack(in, out);
                }
            }
        }
    }
}
