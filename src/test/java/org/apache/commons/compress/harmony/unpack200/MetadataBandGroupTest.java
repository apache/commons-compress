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
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import org.apache.commons.compress.harmony.pack200.Pack200Exception;
import org.apache.commons.compress.harmony.unpack200.bytecode.AnnotationDefaultAttribute;
import org.apache.commons.compress.harmony.unpack200.bytecode.Attribute;
import org.apache.commons.compress.harmony.unpack200.bytecode.CPUTF8;
import org.apache.commons.compress.harmony.unpack200.bytecode.ClassConstantPool;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Exercises metadata construction and all subsequent walks through attribute serialization.
 */
@Timeout(30)
class MetadataBandGroupTest {

    private static final CPUTF8 TYPE = new CPUTF8("LExample;");
    private static final CPUTF8 NAME = new CPUTF8("value");
    private static final CPUTF8 LEAF = new CPUTF8("leaf");

    private static Stream<Arguments> deepValues() {
        return Stream.of("RVA", "RIA", "RVPA", "RIPA", "AD")
                .flatMap(type -> Stream.of('[', '@', 'm').map(shape -> Arguments.of(type, shape)));
    }

    private static MetadataBandGroup group(final String type) {
        final MetadataBandGroup group = new MetadataBandGroup(type, null);
        group.anno_N = new int[] { 1 };
        group.param_NB = new int[] { 1 };
        group.type_RS = new CPUTF8[][] { { TYPE } };
        group.pair_N = new int[][] { { 1 } };
        group.name_RU = type.equals("AD") ? null : new CPUTF8[] { NAME };
        group.nestname_RU = new CPUTF8[0];
        return group;
    }

    private static ClassConstantPool pool(final List<Attribute> attributes) {
        final ClassConstantPool pool = new ClassConstantPool();
        attributes.forEach(pool::add);
        pool.addNestedEntries();
        pool.resolve(new Segment());
        return pool;
    }

    private static byte[] write(final Attribute attribute) throws IOException {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (DataOutputStream dos = new DataOutputStream(out)) {
            attribute.write(dos);
        }
        return out.toByteArray();
    }

    @BeforeEach
    void setAttributeNames() {
        MetadataBandGroup.setRvaAttributeName(new CPUTF8("RuntimeVisibleAnnotations"));
        MetadataBandGroup.setRiaAttributeName(new CPUTF8("RuntimeInvisibleAnnotations"));
        MetadataBandGroup.setRvpaAttributeName(new CPUTF8("RuntimeVisibleParameterAnnotations"));
        MetadataBandGroup.setRipaAttributeName(new CPUTF8("RuntimeInvisibleParameterAnnotations"));
        AnnotationDefaultAttribute.setAttributeName(new CPUTF8("AnnotationDefault"));
    }

    @ParameterizedTest
    @MethodSource("deepValues")
    void testDeepValues(final String type, final char shape) throws IOException {
        final int depth = 10000;
        final MetadataBandGroup group = group(type);
        group.T = new int[depth + 1];
        int arrays = 0;
        int annotations = 0;
        for (int i = 0; i < depth; i++) {
            final int tag = shape == 'm' ? (i % 2 == 0 ? '[' : '@') : shape;
            group.T[i] = tag;
            if (tag == '[') {
                arrays++;
            } else {
                annotations++;
            }
        }
        group.T[depth] = 's';
        group.casearray_N = new int[arrays];
        Arrays.fill(group.casearray_N, 1);
        group.nestpair_N = new int[annotations];
        Arrays.fill(group.nestpair_N, 1);
        group.nesttype_RS = new CPUTF8[annotations];
        Arrays.fill(group.nesttype_RS, TYPE);
        group.nestname_RU = new CPUTF8[annotations];
        Arrays.fill(group.nestname_RU, NAME);
        group.cases_RU = new CPUTF8[] { LEAF };
        final List<Attribute> attributes = group.getAttributes();
        assertEquals(1, attributes.size());
        assertSame(attributes, group.getAttributes());
        final ClassConstantPool pool = pool(attributes);
        final ByteArrayOutputStream expected = new ByteArrayOutputStream();
        try (DataOutputStream dos = new DataOutputStream(expected)) {
            if (!type.equals("AD")) {
                if (type.contains("P")) {
                    dos.writeByte(1);
                }
                dos.writeShort(1);
                dos.writeShort(pool.indexOf(TYPE));
                dos.writeShort(1);
                dos.writeShort(pool.indexOf(NAME));
            }
            for (int i = 0; i < depth; i++) {
                dos.writeByte(group.T[i]);
                if (group.T[i] == '[') {
                    dos.writeShort(1);
                } else {
                    dos.writeShort(pool.indexOf(TYPE));
                    dos.writeShort(1);
                    dos.writeShort(pool.indexOf(NAME));
                }
            }
            dos.writeByte('s');
            dos.writeShort(pool.indexOf(LEAF));
        }
        final byte[] actual = write(attributes.get(0));
        assertArrayEquals(expected.toByteArray(), Arrays.copyOfRange(actual, 6, actual.length));
    }

    @Test
    void testDefaultsConsumeNestedTagsOnlyOnce() throws IOException {
        final MetadataBandGroup group = group("AD");
        final CPUTF8 second = new CPUTF8("second");
        final CPUTF8 third = new CPUTF8("third");
        group.T = new int[] { '[', '@', 's', 's', '@', '[' };
        group.casearray_N = new int[] { 1, 0 };
        group.nestpair_N = new int[] { 1, 0 };
        group.nesttype_RS = new CPUTF8[] { TYPE, TYPE };
        group.nestname_RU = new CPUTF8[] { NAME };
        group.cases_RU = new CPUTF8[] { second, third };
        final List<Attribute> attributes = group.getAttributes();
        assertEquals(4, attributes.size());
        final ClassConstantPool pool = pool(attributes);
        final byte[][] expected = {
                { '[', 0, 1, '@', 0, (byte) pool.indexOf(TYPE), 0, 1, 0, (byte) pool.indexOf(NAME), 's', 0, (byte) pool.indexOf(second) },
                { 's', 0, (byte) pool.indexOf(third) },
                { '@', 0, (byte) pool.indexOf(TYPE), 0, 0 },
                { '[', 0, 0 } };
        for (int i = 0; i < expected.length; i++) {
            final byte[] actual = write(attributes.get(i));
            assertArrayEquals(expected[i], Arrays.copyOfRange(actual, 6, actual.length));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = { "RVA", "RIA", "RVPA", "RIPA" })
    void testNestedNamesAndSiblingsKeepBandOrder(final String type) throws IOException {
        final MetadataBandGroup group = group(type);
        final CPUTF8 outerA = new CPUTF8("outerA");
        final CPUTF8 outerB = new CPUTF8("outerB");
        final CPUTF8 innerA = new CPUTF8("innerA");
        final CPUTF8 innerB = new CPUTF8("innerB");
        final CPUTF8 nestedType = new CPUTF8("LNested;");
        final CPUTF8[] strings = { new CPUTF8("first"), new CPUTF8("second"), new CPUTF8("third"), new CPUTF8("fourth") };
        group.pair_N = new int[][] { { 2 } };
        group.name_RU = new CPUTF8[] { outerA, outerB };
        group.T = new int[] { '[', '@', 's', '[', 's', 's', 's' };
        group.casearray_N = new int[] { 2, 1 };
        group.nestpair_N = new int[] { 2 };
        group.nesttype_RS = new CPUTF8[] { nestedType };
        group.nestname_RU = new CPUTF8[] { innerA, innerB };
        group.cases_RU = strings;
        final List<Attribute> attributes = group.getAttributes();
        final ClassConstantPool pool = pool(attributes);
        final ByteArrayOutputStream expected = new ByteArrayOutputStream();
        try (DataOutputStream dos = new DataOutputStream(expected)) {
            if (type.contains("P")) {
                dos.writeByte(1);
            }
            dos.writeShort(1);
            dos.writeShort(pool.indexOf(TYPE));
            dos.writeShort(2);
            dos.writeShort(pool.indexOf(outerA));
            dos.writeByte('[');
            dos.writeShort(2);
            dos.writeByte('@');
            dos.writeShort(pool.indexOf(nestedType));
            dos.writeShort(2);
            dos.writeShort(pool.indexOf(innerA));
            dos.writeByte('s');
            dos.writeShort(pool.indexOf(strings[0]));
            dos.writeShort(pool.indexOf(innerB));
            dos.writeByte('[');
            dos.writeShort(1);
            dos.writeByte('s');
            dos.writeShort(pool.indexOf(strings[1]));
            dos.writeByte('s');
            dos.writeShort(pool.indexOf(strings[2]));
            dos.writeShort(pool.indexOf(outerB));
            dos.writeByte('s');
            dos.writeShort(pool.indexOf(strings[3]));
        }
        final byte[] actual = write(attributes.get(0));
        assertArrayEquals(expected.toByteArray(), Arrays.copyOfRange(actual, 6, actual.length));
    }

    @ParameterizedTest
    @ValueSource(ints = { -1, 2, Integer.MAX_VALUE })
    void testInvalidArraySize(final int count) {
        final MetadataBandGroup group = group("AD");
        group.T = new int[] { '[', 's' };
        group.casearray_N = new int[] { count };
        assertThrows(Pack200Exception.class, group::getAttributes);
        assertThrows(Pack200Exception.class, group::getAttributes);
    }

    @ParameterizedTest
    @ValueSource(ints = { -1, 2, Integer.MAX_VALUE })
    void testInvalidNestedPairCount(final int count) {
        final MetadataBandGroup group = group("AD");
        group.T = new int[] { '@', 's' };
        group.nesttype_RS = new CPUTF8[] { TYPE };
        group.nestpair_N = new int[] { count };
        assertThrows(Pack200Exception.class, group::getAttributes);
    }

    @Test
    void testMissingNestedName() {
        final MetadataBandGroup group = group("AD");
        group.T = new int[] { '@', 's' };
        group.nesttype_RS = new CPUTF8[] { TYPE };
        group.nestpair_N = new int[] { 1 };
        assertThrows(Pack200Exception.class, group::getAttributes);
    }

    @Test
    void testMissingSiblingTag() {
        final MetadataBandGroup group = group("AD");
        group.T = new int[] { '[', '[', 's' };
        group.casearray_N = new int[] { 2, 1 };
        group.cases_RU = new CPUTF8[] { LEAF };
        assertThrows(Pack200Exception.class, group::getAttributes);
    }

    @ParameterizedTest
    @ValueSource(strings = { "RVA", "RIA", "RVPA", "RIPA" })
    void testMultipleAttributesAndAnnotations(final String type) throws IOException {
        final boolean parameter = type.contains("P");
        final MetadataBandGroup group = group(type);
        group.param_NB = new int[] { 2, 1 };
        group.anno_N = parameter ? new int[] { 2, 0, 1 } : new int[] { 2, 1 };
        group.type_RS = parameter ? new CPUTF8[][] { { TYPE, TYPE }, {}, { TYPE } } : new CPUTF8[][] { { TYPE, TYPE }, { TYPE } };
        group.pair_N = parameter ? new int[][] { { 1, 0 }, {}, { 1 } } : new int[][] { { 1, 0 }, { 1 } };
        group.name_RU = new CPUTF8[] { NAME, NAME };
        group.T = new int[] { '[', 's', 's' };
        group.casearray_N = new int[] { 1 };
        final CPUTF8 second = new CPUTF8("second");
        group.cases_RU = new CPUTF8[] { LEAF, second };
        final List<Attribute> attributes = group.getAttributes();
        assertEquals(2, attributes.size());
        for (int i = 0; i < 2; i++) {
            // These attributes belong to different classes or methods and must not be deduplicated into one pool entry.
            final ClassConstantPool pool = pool(Collections.singletonList(attributes.get(i)));
            final ByteArrayOutputStream expected = new ByteArrayOutputStream();
            try (DataOutputStream dos = new DataOutputStream(expected)) {
                if (parameter) {
                    dos.writeByte(i == 0 ? 2 : 1);
                }
                dos.writeShort(i == 0 ? 2 : 1);
                dos.writeShort(pool.indexOf(TYPE));
                dos.writeShort(1);
                dos.writeShort(pool.indexOf(NAME));
                if (i == 0) {
                    dos.writeByte('[');
                    dos.writeShort(1);
                }
                dos.writeByte('s');
                dos.writeShort(pool.indexOf(i == 0 ? LEAF : second));
                if (i == 0) {
                    dos.writeShort(pool.indexOf(TYPE));
                    dos.writeShort(0);
                    if (parameter) {
                        dos.writeShort(0);
                    }
                }
            }
            final byte[] actual = write(attributes.get(i));
            assertArrayEquals(expected.toByteArray(), Arrays.copyOfRange(actual, 6, actual.length));
        }
    }

    @Test
    void testNoDefaults() throws IOException {
        final MetadataBandGroup group = group("AD");
        group.T = new int[0];
        assertEquals(0, group.getAttributes().size());
    }

    @ParameterizedTest
    @CsvSource({ "[, [", "[, @", "@, [", "@, @" })
    void testCombinedChildCountsMustFitRemainingTags(final char outer, final char inner) {
        final MetadataBandGroup group = group("AD");
        group.T = new int[] { outer, inner, 's', 's' };
        // Each count fits by itself, but the inner node's children would consume tags owed to the outer node's siblings.
        group.casearray_N = IntStream.range(0, 2).filter(i -> group.T[i] == '[').map(i -> i == 0 ? 3 : 2).toArray();
        group.nestpair_N = IntStream.range(0, 2).filter(i -> group.T[i] == '@').map(i -> i == 0 ? 3 : 2).toArray();
        group.nesttype_RS = new CPUTF8[] { TYPE, TYPE };
        group.nestname_RU = new CPUTF8[] { NAME, NAME, NAME, NAME, NAME };
        // Reject the impossible shape before allocating its descendant arrays or attempting to consume scalar bands.
        group.cases_RU = new CPUTF8[0];
        assertThrows(Pack200Exception.class, group::getAttributes);
    }
}
