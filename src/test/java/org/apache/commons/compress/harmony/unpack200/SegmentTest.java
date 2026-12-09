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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.jar.JarInputStream;
import java.util.jar.JarOutputStream;
import java.util.stream.IntStream;

import org.apache.commons.compress.AbstractTempDirTest;
import org.apache.commons.compress.harmony.pack200.Codec;
import org.apache.commons.io.IOUtils;
import org.apache.commons.io.input.BoundedInputStream;
import org.apache.commons.io.output.NullOutputStream;
import org.apache.commons.lang3.StringUtils;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.Opcodes;

/**
 * Tests for org.apache.commons.compress.harmony.unpack200.Segment.
 */
class SegmentTest extends AbstractTempDirTest {

    @Test
    void testHelloWorld() throws Exception {
        final File file = createTempFile("hello", "world.jar");
        try (InputStream in = Segment.class.getResourceAsStream("/pack200/HelloWorld.pack");
                JarOutputStream out = new JarOutputStream(new FileOutputStream(file))) {
            new Segment().unpack(in, out);
        }
        try (JarFile jarFile = new JarFile(file)) {
            final JarEntry entry = jarFile.getJarEntry("org/apache/harmony/archive/tests/internal/pack200/HelloWorld.class");
            assertNotNull(entry);
            final InputStream ours = jarFile.getInputStream(entry);
            try (JarFile jarFile2 = new JarFile(new File(Segment.class.getResource("/pack200/hw.jar").toURI()))) {
                final JarEntry entry2 = jarFile2.getJarEntry("org/apache/harmony/archive/tests/internal/pack200/HelloWorld.class");
                assertNotNull(entry2);
                final InputStream expected = jarFile2.getInputStream(entry2);
                try (BufferedReader reader1 = new BufferedReader(new InputStreamReader(ours));
                        BufferedReader reader2 = new BufferedReader(new InputStreamReader(expected))) {
                    String line1 = reader1.readLine();
                    String line2 = reader2.readLine();
                    int i = 1;
                    while (line1 != null || line2 != null) {
                        assertEquals(line2, line1, "Unpacked class files differ ar line " + i);
                        line1 = reader1.readLine();
                        line2 = reader2.readLine();
                        i++;
                    }
                }
            }
        }
    }

    @Test
    void testInterfaceOnly() throws Exception {
        final File file = createTempFile("Interface", "Only.jar");
        try (InputStream in = Segment.class.getResourceAsStream("/pack200/InterfaceOnly.pack");
                JarOutputStream out = new JarOutputStream(new FileOutputStream(file))) {
            new Segment().unpack(in, out);
        }
    }

    @Test
    void testJustResources() throws Exception {
        final File file = createTempFile("just", "resources.jar");
        try (InputStream in = Segment.class.getResourceAsStream("/pack200/JustResources.pack");
                JarOutputStream out = new JarOutputStream(new FileOutputStream(file))) {
            new Segment().unpack(in, out);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {
    // @formatter:off
            "bandint_oom.pack",
            "cpfloat_oom.pack",
            "cputf8_oom.pack",
            "favoured_oom.pack",
            "filebits_oom.pack",
            "flags_oom.pack",
            "references_oom.pack",
            "segment_header_oom.pack",
            "signatures_oom.pack"
            // @formatter:on
    })
    // Tests of various files that can cause out of memory errors
    void testParsingOOMBounded(final String testFileName) throws Exception {
        final URL url = Segment.class.getResource("/org/apache/commons/compress/pack/" + testFileName);
        try (BoundedInputStream in = Pack200UnpackerAdapter.newBoundedInputStream(url);
                JarOutputStream out = new JarOutputStream(NullOutputStream.INSTANCE)) {
            assertThrows(IOException.class, () -> new Segment().unpack(in, out));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {
    // @formatter:off
            "bandint_oom.pack",
            "cpfloat_oom.pack",
            "cputf8_oom.pack",
            "favoured_oom.pack",
            "filebits_oom.pack",
            "flags_oom.pack",
            "references_oom.pack",
            "segment_header_oom.pack",
            "signatures_oom.pack"
            // @formatter:on
    })
    // Tests of various files that can cause out of memory errors
    void testParsingOOMUnounded(final String testFileName) throws Exception {
        try (InputStream in = Segment.class.getResourceAsStream("/org/apache/commons/compress/pack/" + testFileName);
                JarOutputStream out = new JarOutputStream(NullOutputStream.INSTANCE)) {
            assertThrows(IOException.class, () -> new Segment().unpack(in, out));
        }
    }

    /**
     * Exercises inner-class reconstruction through the constant-pool and inner-class bands of a packed segment.
     *
     * @throws Exception if encoding or unpacking fails.
     */
    @Test
    @Timeout(10)
    void testUnpackManyInnerClassSeparators() throws Exception {
        final String className = StringUtils.repeat('$', 64_000);
        final ByteArrayOutputStream packed = new ByteArrayOutputStream();
        packed.write(new byte[] { (byte) 0xca, (byte) 0xfe, (byte) 0xd0, 0x0d });
        packed.write(Codec.UNSIGNED5.encode(new int[] { 7, 150, 0 })); // Version and options.
        // Two UTF-8 entries (the implicit empty string and className), one class reference, and no other constants.
        packed.write(Codec.UNSIGNED5.encode(new int[] { 2, 0, 1, 0, 0, 0, 0, 0 }));
        packed.write(Codec.UNSIGNED5.encode(new int[] { 1, 0, 52, 0 })); // One IC tuple, default class version, and no emitted classes.
        packed.write(Codec.UNSIGNED5.encode(className.length())); // cp_Utf8_suffix; there are no prefix values.
        packed.write(className.getBytes(StandardCharsets.US_ASCII)); // '$' is a single byte in CHAR3.
        packed.write(Codec.UDELTA5.encode(1)); // cp_Class refers to className.
        packed.write(Codec.UDELTA5.encode(0)); // ic_this_class refers to the only cp_Class entry.
        packed.write(Codec.UNSIGNED5.encode(0)); // ic_flags: infer the outer and inner names.

        final Segment segment = new Segment();
        try (InputStream in = new ByteArrayInputStream(packed.toByteArray());
                JarOutputStream out = new JarOutputStream(NullOutputStream.INSTANCE)) {
            segment.unpack(in, out);
        }
        final IcTuple[] tuples = segment.getIcBands().getIcTuples();
        assertEquals(1, tuples.length);
        final IcTuple tuple = tuples[0];
        assertEquals(className, tuple.getC());
        assertEquals(className.substring(1), tuple.outerClassString());
        assertEquals("", tuple.simpleClassName());
        assertTrue(tuple.isAnonymous());
        assertFalse(tuple.isMember());
        assertTrue(tuple.outerIsAnonymous());
    }

    /**
     * Exercises global tuple lookup during class-band reading and verifies the emitted InnerClasses attribute.
     *
     * @throws Exception if encoding or unpacking fails.
     */
    @Test
    void testUnpackManyLocalInnerClasses() throws Exception {
        final int count = 1024;
        final String[] classes = new String[count + 2];
        classes[0] = "Host";
        classes[1] = "java/lang/Object";
        for (int i = 0; i < count; i++) {
            classes[i + 2] = String.format(Locale.ROOT, "p/Outer$Inner%04d", i);
        }
        final ByteArrayOutputStream packed = new ByteArrayOutputStream();
        packed.write(new byte[] { (byte) 0xca, (byte) 0xfe, (byte) 0xd0, 0x0d });
        packed.write(Codec.UNSIGNED5.encode(new int[] { 7, 150, 16 })); // Version and file-count option.
        packed.write(Codec.UNSIGNED5.encode(new int[] { 0, 0, 0, 0, 1 })); // Streaming size, next segment, time, and one file.
        // The implicit empty UTF-8 string, class names, and no other constants.
        packed.write(Codec.UNSIGNED5.encode(new int[] { classes.length + 1, 0, classes.length, 0, 0, 0, 0, 0 }));
        packed.write(Codec.UNSIGNED5.encode(new int[] { count, 0, 52, 1 })); // IC count, default class version, and one class.
        packed.write(Codec.DELTA5.encode(new int[classes.length - 1])); // No shared UTF-8 prefixes.
        packed.write(Codec.UNSIGNED5.encode(IntStream.range(0, classes.length).map(i -> classes[i].length()).toArray()));
        for (final String name : classes) {
            packed.write(name.getBytes(StandardCharsets.US_ASCII)); // These ASCII characters are single-byte CHAR3 values.
        }
        packed.write(Codec.UDELTA5.encode(IntStream.rangeClosed(1, classes.length).toArray())); // cp_Class.
        packed.write(Codec.UDELTA5.encode(IntStream.range(2, classes.length).toArray())); // ic_this_class.
        packed.write(Codec.UNSIGNED5.encode(IntStream.generate(() -> 1).limit(count).toArray())); // ic_flags: public.
        packed.write(Codec.DELTA5.encode(0)); // class_this: Host.
        packed.write(Codec.DELTA5.encode(1)); // class_super: java/lang/Object.
        packed.write(Codec.DELTA5.encode(0)); // No interfaces.
        packed.write(Codec.DELTA5.encode(0)); // No fields.
        packed.write(Codec.DELTA5.encode(0)); // No methods.
        packed.write(Codec.UNSIGNED5.encode(1 | 1 << 23)); // Public class with an InnerClasses attribute.
        packed.write(Codec.UNSIGNED5.encode(count)); // class_InnerClasses_N.
        packed.write(Codec.UNSIGNED5.encode(IntStream.range(2, classes.length).toArray())); // class_InnerClasses_RC.
        packed.write(Codec.UNSIGNED5.encode(new int[count])); // All entries inherit global flags and names.
        packed.write(Codec.UNSIGNED5.encode(0)); // Empty file name denotes the class.
        packed.write(Codec.UNSIGNED5.encode(0)); // No separate file bits.

        final ByteArrayOutputStream jar = new ByteArrayOutputStream();
        try (JarOutputStream out = new JarOutputStream(jar)) {
            new Segment().unpack(new ByteArrayInputStream(packed.toByteArray()), out);
        }
        final List<String> innerClassNames = new ArrayList<>();
        try (JarInputStream in = new JarInputStream(new ByteArrayInputStream(jar.toByteArray()))) {
            assertEquals("Host.class", in.getNextJarEntry().getName());
            new ClassReader(IOUtils.toByteArray(in)).accept(new ClassVisitor(Opcodes.ASM9) {
                @Override
                public void visitInnerClass(final String name, final String outerName, final String innerName, final int access) {
                    assertEquals("p/Outer", outerName);
                    assertEquals(name.substring(name.indexOf('$') + 1), innerName);
                    assertEquals(Opcodes.ACC_PUBLIC, access);
                    innerClassNames.add(name);
                }
            }, 0);
        }
        assertEquals(count, innerClassNames.size());
        for (int i = 0; i < count; i++) {
            assertEquals(classes[i + 2], innerClassNames.get(i));
        }
    }

}
