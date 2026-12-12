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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.jar.JarEntry;
import java.util.jar.JarInputStream;
import java.util.jar.JarOutputStream;

import org.apache.commons.compress.compressors.pack200.Pack200CompressorInputStream;
import org.apache.commons.compress.harmony.pack200.Codec;
import org.apache.commons.compress.harmony.pack200.Pack200Exception;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Exercises codec nesting through complete Pack200 input streams.
 */
@Timeout(10)
class CodecNestingTest {

    private static byte[] maliciousArchive(final int value) throws IOException {
        final byte[] headers = new byte[65536];
        Arrays.fill(headers, (byte) value);
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(new byte[] { (byte) 0xca, (byte) 0xfe, (byte) 0xd0, 0x0d });
        // Special formats, band header size, three UTF-8 entries, and otherwise empty pools and classes.
        out.write(Codec.UNSIGNED5.encode(new int[] { 7, 150, 1, headers.length, 0, 3, 0, 0, 0, 0, 0, 0, 0, 0, 0, 52, 0 }));
        out.write(headers);
        out.write(Codec.DELTA5.encode(-1 - value));
        return out.toByteArray();
    }

    private static byte[] validArchive(final int runs) throws IOException {
        final int prefixCount = 4 * runs + 1;
        final int utf8Count = prefixCount + 2;
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(new byte[] { (byte) 0xca, (byte) 0xfe, (byte) 0xd0, 0x0d });
        // One resource file, UTF-8 constants, no other constant pools or classes.
        out.write(Codec.UNSIGNED5.encode(new int[] { 7, 150, 17, 0, 0, 0, 0, 1, runs, 0, utf8Count, 0, 0, 0, 0, 0, 0, 0, 0, 0, 52, 0 }));
        for (int i = 1; i < runs; i++) {
            out.write(125); // K=4, A=default, explicit B.
        }
        out.write(1); // Terminal BYTE1 codec.
        out.write(Codec.DELTA5.encode(-126)); // Switch the UTF-8 prefix band to codec 125.
        out.write(new byte[prefixCount]);
        final int[] suffixes = new int[utf8Count - 1];
        Arrays.fill(suffixes, 1);
        out.write(Codec.UNSIGNED5.encode(suffixes));
        final int[] characters = new int[utf8Count - 1];
        Arrays.setAll(characters, i -> i + 1);
        out.write(Codec.CHAR3.encode(characters));
        out.write(Codec.UNSIGNED5.encode(120)); // UTF-8 constant 120 is "x".
        out.write(Codec.UNSIGNED5.encode(1)); // Resource size.
        out.write('!');
        return out.toByteArray();
    }

    @ParameterizedTest
    @ValueSource(ints = { 117, 141 })
    void testMalformedNestingFailsThroughCompressor(final int value) throws IOException {
        final byte[] archive = maliciousArchive(value);
        assertThrows(Pack200Exception.class,
                () -> Pack200CompressorInputStream.builder().setInputStream(new ByteArrayInputStream(archive)).get());
    }

    @ParameterizedTest
    @ValueSource(ints = { 117, 141 })
    void testMalformedNestingFailsThroughUnpacker(final int value) throws IOException {
        final byte[] archive = maliciousArchive(value);
        try (JarOutputStream out = new JarOutputStream(new ByteArrayOutputStream())) {
            final Pack200Exception exception = assertThrows(Pack200Exception.class,
                    () -> new Pack200UnpackerAdapter().unpack(new ByteArrayInputStream(archive), out));
            assertInstanceOf(Pack200Exception.class, exception.getCause());
        }
    }

    @ParameterizedTest
    @ValueSource(ints = { 64, 65, 200, 2048 })
    void testValidLongRunChain(final int runs) throws IOException {
        final byte[] archive = validArchive(runs);
        try (Pack200CompressorInputStream unpacked = Pack200CompressorInputStream.builder().setInputStream(new ByteArrayInputStream(archive)).get();
                JarInputStream jar = new JarInputStream(unpacked)) {
            final JarEntry entry = jar.getNextJarEntry();
            assertNotNull(entry);
            assertEquals("x", entry.getName());
            assertEquals('!', jar.read());
            assertEquals(-1, jar.read());
            assertNull(jar.getNextJarEntry());
        }
    }
}
