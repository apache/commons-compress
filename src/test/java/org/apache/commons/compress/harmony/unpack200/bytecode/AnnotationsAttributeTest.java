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
package org.apache.commons.compress.harmony.unpack200.bytecode;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import org.apache.commons.compress.harmony.pack200.Pack200Exception;
import org.apache.commons.compress.harmony.unpack200.Segment;
import org.apache.commons.compress.harmony.unpack200.bytecode.AnnotationsAttribute.Annotation;
import org.apache.commons.compress.harmony.unpack200.bytecode.AnnotationsAttribute.ElementValue;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Checks iterative walks independently of metadata parsing.
 */
@Timeout(30)
class AnnotationsAttributeTest {

    private static ClassConstantPool pool(final List<Object> entries) {
        final ClassConstantPool pool = new ClassConstantPool();
        entries.forEach(entry -> pool.add((ClassFileEntry) entry));
        pool.addNestedEntries();
        pool.resolve(new Segment());
        return pool;
    }

    @ParameterizedTest
    @ValueSource(ints = { 0, 64, 65, 128, 20000 })
    void testDeepMixedWalks(final int depth) throws IOException {
        final CPUTF8 type = new CPUTF8("LNested;");
        final CPUTF8 name = new CPUTF8("value");
        final CPUTF8 leaf = new CPUTF8("leaf");
        ElementValue value = new ElementValue('s', leaf);
        int length = 3;
        int annotations = 0;
        for (int i = 0; i < depth; i++) {
            if (i % 2 == 0) {
                value = new ElementValue('[', new ElementValue[] { value });
                length += 3;
            } else {
                value = new ElementValue('@', new Annotation(1, type, new CPUTF8[] { name }, new ElementValue[] { value }));
                length += 7;
                annotations++;
            }
        }
        final Annotation root = new Annotation(1, type, new CPUTF8[] { name }, new ElementValue[] { value });
        final List<Object> expectedEntries = new ArrayList<>();
        for (int i = 0; i <= annotations; i++) {
            expectedEntries.add(name);
        }
        expectedEntries.add(leaf);
        for (int i = 0; i <= annotations; i++) {
            expectedEntries.add(type);
        }
        assertEquals(expectedEntries, root.getClassFileEntries());
        assertEquals(length, value.getLength());
        assertEquals(length + 6, root.getLength());
        final ClassConstantPool pool = pool(root.getClassFileEntries());
        root.resolve(pool);
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        root.writeBody(new DataOutputStream(out));
        assertEquals(root.getLength(), out.size());
        final byte[] annotationBytes = out.toByteArray();
        out.reset();
        value.resolve(pool);
        value.writeBody(new DataOutputStream(out));
        assertArrayEquals(Arrays.copyOfRange(annotationBytes, 6, annotationBytes.length), out.toByteArray());
        assertEquals(length, out.size());
    }

    @Test
    void testAllScalarTypesAndSharedValues() throws IOException {
        final CPInteger integer = new CPInteger(42, 0);
        final CPDouble doubleValue = new CPDouble(1.5, 1);
        final CPFloat floatValue = new CPFloat(2.5f, 2);
        final CPLong longValue = new CPLong(123L, 3);
        final CPUTF8 text = new CPUTF8("text");
        final CPUTF8 descriptor = new CPUTF8("Ljava/lang/String;");
        final CPClass classValue = new CPClass(new CPUTF8("java/lang/String"), -1);
        final CPNameAndType enumValue = new CPNameAndType(new CPUTF8("LEnum;"), new CPUTF8("CONSTANT"), -1);
        final int[] tags = { 'B', 'C', 'I', 'S', 'Z', 'D', 'F', 'J', 'c', 'c', 's', 'e' };
        final Object[] constants = { integer, integer, integer, integer, integer, doubleValue, floatValue, longValue, descriptor, classValue, text, enumValue };
        final ElementValue[] children = new ElementValue[tags.length + 1];
        final List<Object> expectedEntries = new ArrayList<>();
        for (int i = 0; i < tags.length; i++) {
            children[i] = new ElementValue(tags[i], constants[i]);
            if (constants[i] == enumValue) {
                expectedEntries.add(enumValue.name);
                expectedEntries.add(enumValue.descriptor);
            } else {
                expectedEntries.add(constants[i]);
            }
        }
        children[tags.length] = children[0];
        expectedEntries.add(integer);
        final ElementValue array = new ElementValue('[', children);
        assertEquals(expectedEntries, array.getClassFileEntries());
        final ClassConstantPool pool = pool(array.getClassFileEntries());
        array.resolve(pool);
        final ByteArrayOutputStream expected = new ByteArrayOutputStream();
        try (DataOutputStream dos = new DataOutputStream(expected)) {
            dos.writeByte('[');
            dos.writeShort(children.length);
            for (int i = 0; i < tags.length; i++) {
                dos.writeByte(tags[i]);
                if (constants[i] == enumValue) {
                    dos.writeShort(pool.indexOf(enumValue.name));
                    dos.writeShort(pool.indexOf(enumValue.descriptor));
                } else {
                    dos.writeShort(pool.indexOf((ClassFileEntry) constants[i]));
                }
            }
            dos.writeByte('B');
            dos.writeShort(pool.indexOf(integer));
        }
        final ByteArrayOutputStream actual = new ByteArrayOutputStream();
        array.writeBody(new DataOutputStream(actual));
        assertArrayEquals(expected.toByteArray(), actual.toByteArray());
        assertEquals(expected.size(), array.getLength());
    }

    @Test
    void testEmptyContainersAndSiblingOrder() throws IOException {
        final CPUTF8 type = new CPUTF8("LEmpty;");
        final ElementValue array = new ElementValue('[', new ElementValue[] {
                new ElementValue('@', new Annotation(0, type, new CPUTF8[0], new ElementValue[0])),
                new ElementValue('[', new ElementValue[0]) });
        assertEquals(Arrays.asList(type), array.getClassFileEntries());
        final ClassConstantPool pool = pool(array.getClassFileEntries());
        array.resolve(pool);
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        array.writeBody(new DataOutputStream(out));
        assertArrayEquals(new byte[] { '[', 0, 2, '@', 0, (byte) pool.indexOf(type), 0, 0, '[', 0, 0 }, out.toByteArray());
        assertEquals(out.size(), array.getLength());
    }

    @Test
    void testWritePropagatesIOException() {
        final IOException expected = new IOException("test output failure");
        final ElementValue array = new ElementValue('[', new ElementValue[0]);
        final DataOutputStream output = new DataOutputStream(new OutputStream() {
            @Override
            public void write(final int value) throws IOException {
                throw expected;
            }
        });
        assertSame(expected, assertThrows(IOException.class, () -> array.writeBody(output)));
    }

    @Test
    void testUnknownValueCannotBeWritten() {
        final ElementValue value = new ElementValue('?', null);
        assertEquals(0, value.getLength());
        assertEquals(0, value.getClassFileEntries().size());
        assertThrows(Pack200Exception.class, () -> value.writeBody(new DataOutputStream(new ByteArrayOutputStream())));
    }

    @Test
    void testNestedSubclassOverrides() throws IOException {
        final CPUTF8 elementConstant = new CPUTF8("custom element");
        final CPUTF8 annotationConstant = new CPUTF8("custom annotation");
        final List<String> resolved = new ArrayList<>();
        final ElementValue customValue = new ElementValue('s', new CPUTF8("unused")) {
            @Override
            public List<Object> getClassFileEntries() {
                return Collections.singletonList(elementConstant);
            }

            @Override
            public int getLength() {
                return 5;
            }

            @Override
            public void resolve(final ClassConstantPool pool) {
                assertEquals(elementConstant, pool.get(pool.indexOf(elementConstant)));
                resolved.add("element");
            }

            @Override
            public void writeBody(final DataOutputStream dos) throws IOException {
                dos.write(new byte[] { 1, 2, 3, 4, 5 });
            }
        };
        final Annotation customAnnotation = new Annotation(0, new CPUTF8("LUnused;"), new CPUTF8[0], new ElementValue[0]) {
            @Override
            public List<Object> getClassFileEntries() {
                return Collections.singletonList(annotationConstant);
            }

            @Override
            public int getLength() {
                return 3;
            }

            @Override
            public void resolve(final ClassConstantPool pool) {
                assertEquals(annotationConstant, pool.get(pool.indexOf(annotationConstant)));
                resolved.add("annotation");
            }

            @Override
            public void writeBody(final DataOutputStream dos) throws IOException {
                dos.write(new byte[] { 6, 7, 8 });
            }
        };
        final ElementValue array = new ElementValue('[', new ElementValue[] { customValue, new ElementValue('@', customAnnotation) });
        assertEquals(12, array.getLength());
        assertEquals(Arrays.asList(elementConstant, annotationConstant), array.getClassFileEntries());
        array.resolve(pool(array.getClassFileEntries()));
        assertEquals(Arrays.asList("element", "annotation"), resolved);
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        array.writeBody(new DataOutputStream(out));
        assertArrayEquals(new byte[] { '[', 0, 2, 1, 2, 3, 4, 5, '@', 6, 7, 8 }, out.toByteArray());
    }

    @Test
    void testSubclassOverridesCanDelegateToSuper() throws IOException {
        final List<String> calls = new ArrayList<>();
        final CPUTF8 leaf = new CPUTF8("leaf");
        final CPUTF8 type = new CPUTF8("LNested;");
        final CPUTF8 name = new CPUTF8("value");
        final ElementValue customValue = new ElementValue('s', leaf) {
            @Override
            public List<Object> getClassFileEntries() {
                calls.add("value entries");
                return super.getClassFileEntries();
            }

            @Override
            public int getLength() {
                calls.add("value length");
                return super.getLength();
            }

            @Override
            public void resolve(final ClassConstantPool pool) {
                calls.add("value resolve");
                super.resolve(pool);
            }

            @Override
            public void writeBody(final DataOutputStream dos) throws IOException {
                calls.add("value write");
                super.writeBody(dos);
            }
        };
        final Annotation customAnnotation = new Annotation(1, type, new CPUTF8[] { name }, new ElementValue[] { customValue }) {
            @Override
            public List<Object> getClassFileEntries() {
                calls.add("annotation entries");
                return super.getClassFileEntries();
            }

            @Override
            public int getLength() {
                calls.add("annotation length");
                return super.getLength();
            }

            @Override
            public void resolve(final ClassConstantPool pool) {
                calls.add("annotation resolve");
                super.resolve(pool);
            }

            @Override
            public void writeBody(final DataOutputStream dos) throws IOException {
                calls.add("annotation write");
                super.writeBody(dos);
            }
        };
        final ElementValue root = new ElementValue('@', customAnnotation);
        final List<Object> entries = root.getClassFileEntries();
        assertEquals(Arrays.asList(name, leaf, type), entries);
        assertEquals(10, root.getLength());
        final ClassConstantPool pool = pool(entries);
        root.resolve(pool);
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        root.writeBody(new DataOutputStream(out));
        assertArrayEquals(new byte[] { '@', 0, (byte) pool.indexOf(type), 0, 1, 0, (byte) pool.indexOf(name), 's', 0, (byte) pool.indexOf(leaf) },
                out.toByteArray());
        assertEquals(Arrays.asList("annotation entries", "value entries", "annotation length", "value length",
                "annotation resolve", "value resolve", "annotation write", "value write"), calls);
    }
}
