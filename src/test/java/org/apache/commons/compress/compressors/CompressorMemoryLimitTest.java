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
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.SequenceInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.concurrent.TimeUnit;
import java.util.zip.CRC32;

import org.apache.commons.compress.AbstractTest;
import org.apache.commons.compress.MemoryLimitException;
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry;
import org.apache.commons.compress.archivers.zip.ZipArchiveInputStream;
import org.apache.commons.compress.archivers.zip.ZipFile;
import org.apache.commons.compress.compressors.lzma.LZMACompressorInputStream;
import org.apache.commons.compress.compressors.pack200.Pack200CompressorInputStream;
import org.apache.commons.compress.compressors.xz.XZCompressorInputStream;
import org.apache.commons.compress.compressors.z.ZCompressorInputStream;
import org.apache.commons.io.IOUtils;
import org.apache.commons.io.channels.ByteArraySeekableByteChannel;
import org.apache.commons.lang3.SystemUtils;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.tukaani.xz.LZMA2Options;
import org.tukaani.xz.LZMAOutputStream;

/**
 * Tests default memory limits through the public entry points.
 */
class CompressorMemoryLimitTest extends AbstractTest {

    /**
     * Runs large-header regressions in a separate JVM with a small heap.
     */
    public static class LargeHeaderProbe {

        private static void assertFactoryLimit(final CompressorStreamFactory factory, final String name, final byte[] bytes, final boolean autoDetect)
                throws Exception {
            if (CompressorStreamFactory.XZ.equals(name)) {
                for (final boolean skip : new boolean[] { false, true }) {
                    try (InputStream input = create(factory, name, bytes, autoDetect)) {
                        final MemoryLimitException exception = assertThrows(MemoryLimitException.class, () -> {
                            if (skip) {
                                input.skip(1);
                            } else {
                                input.read();
                            }
                        });
                        assertEquals(CompressorStreamFactory.DEFAULT_MEMORY_LIMIT_KIB, exception.getMemoryLimitInKb());
                    }
                }
            } else {
                final CompressorException exception = assertThrows(CompressorException.class, () -> create(factory, name, bytes, autoDetect));
                if (CompressorStreamFactory.LZMA.equals(name)) {
                    final MemoryLimitException cause = assertInstanceOf(MemoryLimitException.class, exception.getCause());
                    assertEquals(CompressorStreamFactory.DEFAULT_MEMORY_LIMIT_KIB, cause.getMemoryLimitInKb());
                } else {
                    assertInstanceOf(CompressorException.class, exception.getCause());
                }
            }
        }

        private static byte[] largeLzmaHeader() {
            final byte[] bytes = new byte[13];
            bytes[0] = 0x5d;
            bytes[4] = 0x60; // 1.5 GiB dictionary, little endian.
            Arrays.fill(bytes, 5, 13, (byte) 0xff); // Unknown uncompressed size.
            return bytes;
        }

        private static byte[] largeXzHeader() {
            final byte[] bytes = { (byte) 0xfd, 0x37, 0x7a, 0x58, 0x5a, 0, 0, 0, 0, 0, 0, 0,
                    2, 0, 0x21, 1, 37, 0, 0, 0, 0, 0, 0, 0 };
            // One LZMA2 filter, dictionary property 37 (1.5 GiB), with valid header checksums.
            writeCrc(bytes, 6, 2, 8);
            writeCrc(bytes, 12, 8, 20);
            return bytes;
        }

        public static void main(final String[] args) throws Exception {
            final byte[] z = { 0x1f, (byte) 0x9d, (byte) 0x9e, 0 };
            final byte[] lzma = largeLzmaHeader();
            final byte[] xz = largeXzHeader();
            for (final CompressorStreamFactory factory : defaultFactories()) {
                for (final boolean autoDetect : new boolean[] { false, true }) {
                    assertFactoryLimit(factory, CompressorStreamFactory.Z, z, autoDetect);
                    assertFactoryLimit(factory, CompressorStreamFactory.LZMA, lzma, autoDetect);
                    assertFactoryLimit(factory, CompressorStreamFactory.XZ, xz, autoDetect);
                }
            }
            for (int codeSize = 18; codeSize <= 31; codeSize++) {
                z[2] = (byte) (0x80 | codeSize);
                assertThrows(CompressorException.class, () -> new ZCompressorInputStream(new ByteArrayInputStream(z)));
                assertThrows(CompressorException.class, () -> new ZCompressorInputStream(new ByteArrayInputStream(z), -1));
            }
            assertThrows(MemoryLimitException.class, () -> new LZMACompressorInputStream(new ByteArrayInputStream(lzma)));
            assertThrows(MemoryLimitException.class, () -> LZMACompressorInputStream.builder().setByteArray(lzma).get());
            try (InputStream input = new XZCompressorInputStream(new ByteArrayInputStream(xz))) {
                assertThrows(MemoryLimitException.class, () -> input.read());
            }
            for (final boolean concatenated : new boolean[] { false, true }) {
                try (InputStream input = XZCompressorInputStream.builder().setByteArray(xz).setDecompressConcatenated(concatenated).get()) {
                    assertThrows(MemoryLimitException.class, () -> input.read());
                }
            }
            final byte[] firstStream = readAllBytes("bla.tar.xz");
            try (InputStream source = new SequenceInputStream(new ByteArrayInputStream(firstStream), new ByteArrayInputStream(xz));
                    InputStream input = XZCompressorInputStream.builder().setInputStream(source).setDecompressConcatenated(true).get()) {
                assertThrows(MemoryLimitException.class, () -> IOUtils.toByteArray(input));
            }
            try (InputStream source = new SequenceInputStream(new ByteArrayInputStream(firstStream), new ByteArrayInputStream(xz));
                    InputStream input = new CompressorStreamFactory(true).createCompressorInputStream(CompressorStreamFactory.XZ, source)) {
                assertThrows(MemoryLimitException.class, () -> IOUtils.toByteArray(input));
            }
            testExplicitLargeLimit();
            testXzZipEntries();
        }

        private static void testExplicitLargeLimit() throws Exception {
            // A known one-byte output lets xz-java reduce the actual dictionary allocation to 4 KiB,
            // while its estimate still reflects the large dictionary declared in the header.
            final ByteArrayOutputStream output = new ByteArrayOutputStream();
            final LZMA2Options options = new LZMA2Options();
            options.setDictSize(4096);
            try (LZMAOutputStream encoder = new LZMAOutputStream(output, options, 1)) {
                encoder.write(42);
            }
            final byte[] packed = output.toByteArray();
            System.arraycopy(largeLzmaHeader(), 1, packed, 1, 4);
            assertThrows(MemoryLimitException.class, () -> LZMACompressorInputStream.builder().setByteArray(packed).get());
            for (final int limit : new int[] { -1, Integer.MAX_VALUE }) {
                try (InputStream input = LZMACompressorInputStream.builder().setByteArray(packed).setMemoryLimitKiB(limit).get()) {
                    assertArrayEquals(new byte[] { 42 }, IOUtils.toByteArray(input));
                }
                for (final boolean autoDetect : new boolean[] { false, true }) {
                    try (InputStream input = create(new CompressorStreamFactory(false, limit), CompressorStreamFactory.LZMA, packed, autoDetect)) {
                        assertArrayEquals(new byte[] { 42 }, IOUtils.toByteArray(input));
                    }
                }
            }
        }

        private static void testXzZipEntries() throws IOException {
            final byte[] packed = readAllBytes("org/apache/commons/compress/zip/test-method-xz.zip");
            final int offset;
            try (ByteArraySeekableByteChannel channel = ByteArraySeekableByteChannel.wrap(packed);
                    ZipFile zip = ZipFile.builder().setChannel(channel).get()) {
                offset = Math.toIntExact(zip.getEntry("LICENSE.txt").getDataOffset());
            }
            final byte[] xz = largeXzHeader();
            System.arraycopy(xz, 0, packed, offset, xz.length);
            try (ByteArraySeekableByteChannel channel = ByteArraySeekableByteChannel.wrap(packed);
                    ZipFile zip = ZipFile.builder().setChannel(channel).get()) {
                final ZipArchiveEntry entry = zip.getEntry("LICENSE.txt");
                try (InputStream input = zip.getInputStream(entry)) {
                    assertThrows(MemoryLimitException.class, () -> input.read());
                }
            }
            try (ZipArchiveInputStream input = new ZipArchiveInputStream(new ByteArrayInputStream(packed))) {
                input.getNextEntry();
                assertThrows(MemoryLimitException.class, () -> input.read());
            }
        }

        private static void writeCrc(final byte[] bytes, final int start, final int length, final int destination) {
            final CRC32 crc = new CRC32();
            crc.update(bytes, start, length);
            final long value = crc.getValue();
            for (int i = 0; i < 4; i++) {
                bytes[destination + i] = (byte) (value >>> (8 * i));
            }
        }
    }

    private static InputStream create(final CompressorStreamFactory factory, final String name, final byte[] packed, final boolean autoDetect)
            throws CompressorException {
        final InputStream source = new ByteArrayInputStream(packed);
        return autoDetect ? factory.createCompressorInputStream(source) : factory.createCompressorInputStream(name, source);
    }

    private static CompressorStreamFactory[] defaultFactories() {
        return new CompressorStreamFactory[] { new CompressorStreamFactory(), new CompressorStreamFactory(false), new CompressorStreamFactory(true),
                CompressorStreamFactory.getSingleton(), CompressorStreamFactory.builder().get() };
    }

    @Test
    void testLargeHeadersWithBoundedHeap(@TempDir final Path directory) throws Exception {
        final Path output = directory.resolve("large-headers.log");
        final String java = Paths.get(System.getProperty("java.home"), "bin", SystemUtils.IS_OS_WINDOWS ? "java.exe" : "java").toString();
        final String classpath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        final Process process = new ProcessBuilder(java, "-Xmx64m", "-cp", classpath, LargeHeaderProbe.class.getName())
                .redirectErrorStream(true).redirectOutput(output.toFile()).start();
        try {
            assertTrue(process.waitFor(30, TimeUnit.SECONDS), "Large-header probe timed out");
            assertEquals(0, process.exitValue(), () -> {
                try {
                    return new String(Files.readAllBytes(output), StandardCharsets.UTF_8);
                } catch (final IOException e) {
                    return e.toString();
                }
            });
        } finally {
            process.destroyForcibly();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = { "Z", "lzma", "xz", "pack" })
    void testFactoryDefaultsAndExplicitLimits(final String extension) throws Exception {
        final String resource = "pack".equals(extension) ? "bla.pack" : "bla.tar." + extension;
        final String name = "pack".equals(extension) ? CompressorStreamFactory.PACK200 : extension;
        final byte[] packed = readAllBytes(resource);
        final byte[] expected;
        try (InputStream input = create(new CompressorStreamFactory(false, -1), name, packed, false)) {
            expected = IOUtils.toByteArray(input);
        }
        for (final boolean autoDetect : new boolean[] { false, true }) {
            for (final CompressorStreamFactory factory : defaultFactories()) {
                try (InputStream input = create(factory, name, packed, autoDetect)) {
                    assertArrayEquals(expected, IOUtils.toByteArray(input));
                }
            }
            for (final int limit : new int[] { -1, 100_000 }) {
                try (InputStream input = create(new CompressorStreamFactory(false, limit), name, packed, autoDetect)) {
                    assertArrayEquals(expected, IOUtils.toByteArray(input));
                }
            }
        }
    }

    @Test
    void testPack200Constructors() throws IOException {
        final byte[] expected;
        try (InputStream input = Pack200CompressorInputStream.builder().setPath(getPath("bla.pack")).get()) {
            expected = IOUtils.toByteArray(input);
        }
        try (InputStream input = new Pack200CompressorInputStream(getFile("bla.pack"))) {
            assertArrayEquals(expected, IOUtils.toByteArray(input));
        }
        try (InputStream source = new ByteArrayInputStream(readAllBytes("bla.pack"));
                InputStream input = new Pack200CompressorInputStream(source)) {
            assertArrayEquals(expected, IOUtils.toByteArray(input));
        }
    }
}
