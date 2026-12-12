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
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.lang.annotation.Annotation;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.TreeSet;
import java.util.jar.JarEntry;
import java.util.jar.JarInputStream;
import java.util.jar.JarOutputStream;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import java.util.zip.GZIPOutputStream;

import org.apache.commons.compress.compressors.pack200.Pack200CompressorInputStream;
import org.apache.commons.compress.harmony.pack200.Codec;
import org.apache.commons.io.IOUtils;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.objectweb.asm.AnnotationVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;

/**
 * Exercises deeply nested metadata through complete Pack200 streams and the JVM annotation reader.
 */
@Timeout(30)
class MetadataNestingTest {

    private static byte[] archive(final String metadataType, final char shape, final int depth, final boolean distinctTypes) throws IOException {
        final boolean method = metadataType.contains("P") || metadataType.equals("AD");
        final String methodForm = metadataType.equals("AD") ? "()L;" : "(I)V";
        final TreeSet<String> constants = new TreeSet<>(Arrays.asList("", "A0", "Example", "L;", "LA0;", "java/lang/Object", "leaf", "value"));
        if (method) {
            constants.add("method");
            constants.add(methodForm);
        }
        if (distinctTypes) {
            for (int i = 1; i <= depth; i++) {
                constants.add("LA" + i + ";");
            }
        }
        final List<String> utf8 = new ArrayList<>(constants);
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(new byte[] { (byte) 0xca, (byte) 0xfe, (byte) 0xd0, 0x0d });
        // One generated class file, three classes, an annotation signature, and an optional method descriptor.
        out.write(Codec.UNSIGNED5.encode(new int[] { 7, 150, 16, 0, 0, 0, 0, 1, utf8.size(), 0, 3, method ? 2 : 1,
                method ? 1 : 0, 0, 0, 0, 0, 0, 52, 1 }));
        out.write(Codec.DELTA5.encode(new int[utf8.size() - 2]));
        final int[] suffixes = new int[utf8.size() - 1];
        final StringBuilder chars = new StringBuilder();
        for (int i = 1; i < utf8.size(); i++) {
            suffixes[i - 1] = utf8.get(i).length();
            chars.append(utf8.get(i));
        }
        out.write(Codec.UNSIGNED5.encode(suffixes));
        out.write(Codec.CHAR3.encode(chars.chars().toArray()));
        out.write(Codec.UDELTA5.encode(new int[] { utf8.indexOf("A0"), utf8.indexOf("Example"), utf8.indexOf("java/lang/Object") }));
        out.write(Codec.DELTA5.encode(method ? new int[] { utf8.indexOf("L;"), utf8.indexOf(methodForm) } : new int[] { utf8.indexOf("L;") }));
        out.write(Codec.UDELTA5.encode(new int[metadataType.equals("AD") ? 2 : 1])); // Class references in the signature forms.
        if (method) {
            out.write(Codec.DELTA5.encode(utf8.indexOf("method")));
            out.write(Codec.UDELTA5.encode(1));
        }
        for (final int value : new int[] { 1, 2, 0, 0, method ? 1 : 0 }) {
            out.write(Codec.DELTA5.encode(value)); // class_this, super, interface, field, and method counts.
        }
        final int attributeIndex = Arrays.asList("RVA", "RIA", "RVPA", "RIPA", "AD").indexOf(metadataType) + 21;
        if (method) {
            out.write(Codec.MDELTA5.encode(0)); // Method descriptor.
        }
        out.write(Codec.UNSIGNED5.encode((1 << attributeIndex) | (method ? 1025 : 33))); // Method or class flags.
        out.write(Codec.UNSIGNED5.encode(depth)); // Recursive metadata callable count.
        if (metadataType.contains("P")) {
            out.write(1); // One annotated parameter.
        }
        if (!metadataType.equals("AD")) {
            out.write(Codec.UNSIGNED5.encode(new int[] { 1, 0, 1, utf8.indexOf("value") }));
        }
        final int[] tags = new int[depth + 1];
        int arrays = 0;
        for (int i = 0; i < depth; i++) {
            tags[i] = shape == 'm' ? (i % 2 == 0 ? '[' : '@') : shape;
            if (tags[i] == '[') {
                arrays++;
            }
        }
        tags[depth] = 's';
        out.write(Codec.BYTE1.encode(tags));
        out.write(Codec.UNSIGNED5.encode(utf8.indexOf("leaf")));
        out.write(Codec.UNSIGNED5.encode(repeated(arrays, 1)));
        final int annotations = depth - arrays;
        final int[] types = new int[annotations];
        for (int i = 0; i < annotations; i++) {
            types[i] = utf8.indexOf("LA" + (distinctTypes ? i + 1 : 0) + ";");
        }
        out.write(Codec.UNSIGNED5.encode(types));
        out.write(Codec.UNSIGNED5.encode(repeated(annotations, 1)));
        out.write(Codec.UNSIGNED5.encode(repeated(annotations, utf8.indexOf("value"))));
        if (method) {
            out.write(Codec.UNSIGNED5.encode(1057)); // Abstract public class, without class attributes.
        }
        out.write(Codec.UNSIGNED5.encode(new int[] { 0, 0 })); // Empty file name selects the generated class; no resource bytes.
        return out.toByteArray();
    }

    private static Stream<Arguments> archives() {
        return Stream.of("RVA", "RIA", "RVPA", "RIPA", "AD").flatMap(type -> Stream.of('[', '@', 'm')
                .flatMap(shape -> IntStream.of(64, 65, 60000).mapToObj(depth -> Arguments.of(type, shape, depth))));
    }

    private static byte[] classBytes(final JarInputStream jar) throws IOException {
        final JarEntry entry = jar.getNextJarEntry();
        assertNotNull(entry);
        assertEquals("Example.class", entry.getName());
        final byte[] bytes = IOUtils.toByteArray(jar);
        assertNull(jar.getNextJarEntry());
        return bytes;
    }

    private static int[] repeated(final int size, final int value) {
        final int[] values = new int[size];
        Arrays.fill(values, value);
        return values;
    }

    private static byte[] unpack(final byte[] packed) throws IOException {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (JarOutputStream jar = new JarOutputStream(out)) {
            new Pack200UnpackerAdapter().unpack(new ByteArrayInputStream(packed), jar);
        }
        try (JarInputStream jar = new JarInputStream(new ByteArrayInputStream(out.toByteArray()))) {
            return classBytes(jar);
        }
    }

    @ParameterizedTest
    @MethodSource("archives")
    void testDeepMetadataThroughBothPublicApis(final String metadataType, final char shape, final int depth) throws IOException {
        final byte[] packed = archive(metadataType, shape, depth, false);
        final boolean method = metadataType.contains("P") || metadataType.equals("AD");
        final byte[] bytes = unpack(packed);
        final ByteArrayOutputStream gzipped = new ByteArrayOutputStream();
        try (GZIPOutputStream gzip = new GZIPOutputStream(gzipped)) {
            gzip.write(packed);
        }
        try (Pack200CompressorInputStream stream = Pack200CompressorInputStream.builder()
                .setInputStream(new ByteArrayInputStream(gzipped.toByteArray())).get();
                JarInputStream jar = new JarInputStream(stream)) {
            assertArrayEquals(bytes, classBytes(jar));
        }
        // Read the output iteratively as well; recursive class readers would mask which parser overflowed.
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(bytes))) {
            assertEquals(0xcafebabe, in.readInt());
            assertEquals(0, in.readUnsignedShort());
            assertEquals(52, in.readUnsignedShort());
            final String[] utf8 = new String[in.readUnsignedShort()];
            for (int i = 1; i < utf8.length; i++) {
                final int tag = in.readUnsignedByte();
                if (tag == 1) {
                    utf8[i] = in.readUTF();
                } else {
                    assertEquals(7, tag);
                    in.readUnsignedShort();
                }
            }
            in.readUnsignedShort(); // Access flags.
            in.readUnsignedShort(); // This class.
            in.readUnsignedShort(); // Superclass.
            assertEquals(0, in.readUnsignedShort()); // Interfaces.
            assertEquals(0, in.readUnsignedShort()); // Fields.
            assertEquals(method ? 1 : 0, in.readUnsignedShort()); // Methods.
            if (method) {
                assertEquals(1025, in.readUnsignedShort()); // Public abstract method.
                assertEquals("method", utf8[in.readUnsignedShort()]);
                assertEquals(metadataType.equals("AD") ? "()LA0;" : "(I)V", utf8[in.readUnsignedShort()]);
            }
            assertEquals(1, in.readUnsignedShort()); // Attributes of the method or class.
            final String attributeName = metadataType.equals("AD") ? "AnnotationDefault"
                    : "Runtime" + (metadataType.contains("I") ? "Invisible" : "Visible") + (metadataType.contains("P") ? "Parameter" : "") + "Annotations";
            assertEquals(attributeName, utf8[in.readUnsignedShort()]);
            final int length = in.readInt();
            assertEquals(length + (method ? 2 : 0), in.available());
            if (!metadataType.equals("AD")) {
                if (metadataType.contains("P")) {
                    assertEquals(1, in.readUnsignedByte());
                }
                assertEquals(1, in.readUnsignedShort());
                assertEquals("LA0;", utf8[in.readUnsignedShort()]);
                assertEquals(1, in.readUnsignedShort());
                assertEquals("value", utf8[in.readUnsignedShort()]);
            }
            for (int i = 0; i < depth; i++) {
                final int expectedTag = shape == 'm' ? (i % 2 == 0 ? '[' : '@') : shape;
                assertEquals(expectedTag, in.readUnsignedByte());
                if (expectedTag == '[') {
                    assertEquals(1, in.readUnsignedShort());
                } else {
                    assertEquals("LA0;", utf8[in.readUnsignedShort()]);
                    assertEquals(1, in.readUnsignedShort());
                    assertEquals("value", utf8[in.readUnsignedShort()]);
                }
            }
            assertEquals('s', in.readUnsignedByte());
            assertEquals("leaf", utf8[in.readUnsignedShort()]);
            if (method) {
                assertEquals(0, in.readUnsignedShort()); // Class attributes.
            }
            assertEquals(-1, in.read());
        }
    }

    @Test
    void testValidDeepAnnotationCanBeReadByJvm() throws Exception {
        final int depth = 128;
        final byte[] bytes = unpack(archive("RVA", '@', depth, true));
        final ClassLoader loader = new ClassLoader(getClass().getClassLoader()) {
            @Override
            protected Class<?> findClass(final String name) throws ClassNotFoundException {
                if (name.equals("Example")) {
                    return defineClass(name, bytes, 0, bytes.length);
                }
                if (!name.matches("A[0-9]+")) {
                    throw new ClassNotFoundException(name);
                }
                final int index = Integer.parseInt(name.substring(1));
                final ClassWriter writer = new ClassWriter(0);
                writer.visit(Opcodes.V1_8, Opcodes.ACC_PUBLIC | Opcodes.ACC_INTERFACE | Opcodes.ACC_ABSTRACT | Opcodes.ACC_ANNOTATION,
                        name, null, "java/lang/Object", new String[] { "java/lang/annotation/Annotation" });
                final AnnotationVisitor retention = writer.visitAnnotation("Ljava/lang/annotation/Retention;", true);
                retention.visitEnum("value", "Ljava/lang/annotation/RetentionPolicy;", "RUNTIME");
                retention.visitEnd();
                final String returnType = index == depth ? "Ljava/lang/String;" : "LA" + (index + 1) + ";";
                writer.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT, "value", "()" + returnType, null, null).visitEnd();
                writer.visitEnd();
                final byte[] annotation = writer.toByteArray();
                return defineClass(name, annotation, 0, annotation.length);
            }
        };
        final Annotation[] annotations = loader.loadClass("Example").getDeclaredAnnotations();
        assertEquals(1, annotations.length);
        Object value = annotations[0];
        for (int i = 0; i <= depth; i++) {
            final Annotation annotation = assertInstanceOf(Annotation.class, value);
            assertEquals("A" + i, annotation.annotationType().getName());
            value = annotation.annotationType().getMethod("value").invoke(annotation);
        }
        assertEquals("leaf", value);
    }
}
