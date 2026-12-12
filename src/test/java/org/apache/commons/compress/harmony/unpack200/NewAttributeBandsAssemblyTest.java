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
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedList;
import java.util.List;
import java.util.Random;

import org.apache.commons.compress.harmony.unpack200.NewAttributeBands.Integral;
import org.apache.commons.compress.harmony.unpack200.NewAttributeBands.Replication;
import org.apache.commons.compress.harmony.unpack200.NewAttributeBands.Union;
import org.apache.commons.compress.harmony.unpack200.NewAttributeBands.UnionCase;
import org.apache.commons.compress.harmony.unpack200.bytecode.Attribute;
import org.apache.commons.compress.harmony.unpack200.bytecode.CPUTF8;
import org.apache.commons.compress.harmony.unpack200.bytecode.ClassConstantPool;
import org.apache.commons.compress.harmony.unpack200.bytecode.NewAttribute;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Tests band offsets and attribute contents when assembling custom Pack200 attributes.
 */
class NewAttributeBandsAssemblyTest extends AbstractBandsTest {

    private static final class TestBands extends NewAttributeBands {

        TestBands(final Segment segment, final String layout) throws IOException {
            super(segment, new AttributeLayout("test", AttributeLayout.CONTEXT_CLASS, layout, 25));
        }

        Object getElement() {
            return attributeLayoutElements.get(0);
        }
    }

    private static void assertBody(final Attribute attribute, final int... expected) throws IOException {
        final ClassConstantPool pool = new ClassConstantPool();
        pool.addWithNestedEntries(attribute);
        pool.resolve(null);
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        attribute.write(new DataOutputStream(out));
        final byte[] bytes = out.toByteArray();
        assertEquals(expected.length + 6, bytes.length);
        final byte[] expectedBytes = new byte[expected.length];
        for (int i = 0; i < expected.length; i++) {
            expectedBytes[i] = (byte) expected[i];
        }
        assertArrayEquals(expectedBytes, Arrays.copyOfRange(bytes, 6, bytes.length));
    }

    private static ByteArrayInputStream input(final int... values) {
        final byte[] bytes = new byte[values.length];
        for (int i = 0; i < values.length; i++) {
            bytes[i] = (byte) values[i];
        }
        return new ByteArrayInputStream(bytes);
    }

    private static NewAttribute newAttribute() {
        return new NewAttribute(new CPUTF8("test"), 25);
    }

    private TestBands newBands(final String layout) throws IOException {
        return new TestBands(new MockSegment() {
            private final CpBands cpBands = new CpBands(this) {
                @Override
                public CPUTF8 cpUTF8Value(final String value) {
                    return cpUTF8Value(value, false);
                }
            };

            @Override
            protected CpBands getCpBands() {
                return cpBands;
            }
        }, layout);
    }

    @Test
    void testCallableContainingUnionAndReplication() throws IOException {
        final List<Attribute> attributes = newBands("[NB[(1)]][TB(1)[NB[B]]()[B]]")
                .parseAttributes(input(2, 0, 1, 1, 9, 1, 2, 1, 10, 11, 12, 90), 3);
        assertBody(attributes.get(0), 2, 1, 2, 10, 11, 9, 90);
        assertBody(attributes.get(1), 0);
        assertBody(attributes.get(2), 1, 1, 1, 12);
    }

    @Test
    void testNestedReplications() throws IOException {
        final List<Attribute> attributes = newBands("NB[NB[B]B]")
                .parseAttributes(input(2, 0, 1, 1, 0, 2, 10, 20, 21, 30, 31, 32), 3);
        assertBody(attributes.get(0), 2, 1, 10, 30, 0, 31);
        assertBody(attributes.get(1), 0);
        assertBody(attributes.get(2), 1, 2, 20, 21, 32);
    }

    @Test
    void testReplicationDirectBandReads() throws IOException {
        final Replication replication = (Replication) newBands("NB[B]").getElement();
        final Integral body = (Integral) replication.getLayoutElements().get(0);
        replication.getCountElement().readBands(input(1, 2), 2);
        body.readBands(input(10, 20, 21), 3);
        NewAttribute attribute = newAttribute();
        replication.addToAttribute(1, attribute);
        assertBody(attribute, 2, 20, 21);
        replication.readBands(input(1, 2, 10, 20, 21), 2);
        attribute = newAttribute();
        replication.addToAttribute(1, attribute);
        assertBody(attribute, 2, 20, 21);
        replication.getCountElement().readBands(input(2, 1), 2);
        attribute = newAttribute();
        replication.addToAttribute(1, attribute);
        assertBody(attribute, 1, 21);
    }

    @Test
    void testReplicationOffsetsInAnyOrder() throws IOException {
        final Replication replication = (Replication) newBands("NB[BB]").getElement();
        replication.readBands(input(2, 0, 1, 3, 10, 11, 12, 13, 14, 15, 20, 21, 22, 23, 24, 25), 4);
        final int[][] expected = { { 2, 10, 20, 11, 21 }, { 0 }, { 1, 12, 22 }, { 3, 13, 23, 14, 24, 15, 25 } };
        for (final int index : new int[] { 0, 1, 2, 3, 3, 0, 2, 1, 3 }) {
            final NewAttribute attribute = newAttribute();
            replication.addToAttribute(index, attribute);
            assertBody(attribute, expected[index]);
        }
    }

    @Test
    void testReplicationReadAgain() throws IOException {
        final TestBands bands = newBands("NB[B]");
        assertEquals(0, bands.parseAttributes(input(), 0).size());
        List<Attribute> attributes = bands.parseAttributes(input(2, 0, 10, 11), 2);
        assertBody(attributes.get(0), 2, 10, 11);
        assertBody(attributes.get(1), 0);
        attributes = bands.parseAttributes(input(0, 1, 20), 2);
        assertBody(attributes.get(0), 0);
        assertBody(attributes.get(1), 1, 20);
        assertEquals(0, bands.parseAttributes(input(), 0).size());
    }

    @Test
    void testReplicationScaling() {
        assertTimeoutPreemptively(Duration.ofSeconds(10), () -> {
            final Replication replication = (Replication) newBands("NB[B]").getElement();
            final int count = 1_000_000;
            replication.readBands(new ByteArrayInputStream(new byte[count]), count);
            final NewAttribute attribute = newAttribute();
            // Empty arrays produce only their count byte, so output grows linearly.
            for (int i = 0; i < count; i++) {
                replication.addToAttribute(i, attribute);
            }
            assertBody(attribute, new int[count]);
        });
    }

    @Test
    void testUnionDirectTagBandReads() throws IOException {
        final Union union = (Union) newBands("TB(1)[B]()[B]").getElement();
        final Integral body = (Integral) union.getUnionCases().get(0).getBody().get(0);
        final Integral defaultBody = (Integral) union.getDefaultCaseBody().get(0);
        union.getUnionTag().readBands(input(1, 9, 1), 3);
        body.readBands(input(10, 11), 2);
        defaultBody.readBands(input(90, 91), 2);
        NewAttribute attribute = newAttribute();
        union.addToAttribute(2, attribute);
        assertBody(attribute, 1, 11);
        union.readBands(input(1, 9, 1, 10, 11, 90), 3);
        attribute = newAttribute();
        union.addToAttribute(2, attribute);
        assertBody(attribute, 1, 11);
        union.getUnionTag().readBands(input(9, 9, 1), 3);
        defaultBody.readBands(input(90, 91), 2);
        attribute = newAttribute();
        union.addToAttribute(2, attribute);
        assertBody(attribute, 1, 10);
        attribute = newAttribute();
        union.addToAttribute(1, attribute);
        assertBody(attribute, 9, 91);
    }

    @Test
    void testUnionCaseListChanges() throws IOException {
        final Union union = (Union) newBands("TB(1)[B](9)[B]()[B]").getElement();
        union.readBands(input(1, 1, 9, 10, 11, 90), 3);
        NewAttribute attribute = newAttribute();
        union.addToAttribute(2, attribute);
        assertBody(attribute, 9, 90);
        Collections.swap(union.getUnionCases(), 0, 1);
        attribute = newAttribute();
        union.addToAttribute(2, attribute);
        assertBody(attribute, 9, 90);
        union.getUnionCases().remove(1);
        ((Integral) union.getDefaultCaseBody().get(0)).readBands(input(80, 81), 2);
        attribute = newAttribute();
        union.addToAttribute(1, attribute);
        assertBody(attribute, 1, 81);
        attribute = newAttribute();
        union.addToAttribute(2, attribute);
        assertBody(attribute, 9, 90);
    }

    @ParameterizedTest
    @ValueSource(strings = { "TB()[]", "TB(1)[]()[]", "TB(1)[]()[B]", "TB()[B]" })
    void testUnionEmptyCasesAndBodies(final String layout) throws IOException {
        final TestBands bands = newBands(layout);
        final boolean hasDefaultBody = layout.endsWith("[B]");
        final List<Attribute> attributes = bands.parseAttributes(hasDefaultBody ? input(9, 9, 90, 91) : input(9, 9), 2);
        for (int i = 0; i < attributes.size(); i++) {
            assertBody(attributes.get(i), hasDefaultBody ? new int[] { 9, 90 + i } : new int[] { 9 });
        }
    }

    @Test
    void testUnionNullDefaultBody() throws IOException {
        final TestBands bands = newBands("");
        final Union union = bands.new Union("B", Collections.emptyList(), null);
        union.readBands(input(9, 9), 2);
        for (int i = 0; i < 2; i++) {
            final NewAttribute attribute = newAttribute();
            union.addToAttribute(i, attribute);
            assertBody(attribute, 9);
        }
    }

    @Test
    void testUnionOffsetsInAnyOrder() throws IOException {
        final Union union = (Union) newBands("TB(1,2)[B](3-4)[B](5)[]()[B]").getElement();
        union.readBands(input(1, 9, 3, 2, 8, 4, 1, 5, 10, 11, 12, 30, 31, 90, 91), 8);
        final int[][] expected = { { 1, 10 }, { 9, 90 }, { 3, 30 }, { 2, 11 }, { 8, 91 }, { 4, 31 }, { 1, 12 }, { 5 } };
        for (final int index : new int[] { 0, 1, 2, 3, 4, 5, 6, 7, 7, 2, 0, 5, 1, 4, 6 }) {
            final NewAttribute attribute = newAttribute();
            union.addToAttribute(index, attribute);
            assertBody(attribute, expected[index]);
        }
    }

    @ParameterizedTest
    @ValueSource(ints = { 0, 1, 3 })
    void testUnionOffsetsMatchPrefixScans(final int caseCount) throws IOException {
        final TestBands bands = newBands("");
        final List<UnionCase> cases = new ArrayList<>();
        for (int i = 0; i < caseCount; i++) {
            cases.add(bands.new UnionCase(Arrays.asList(i, i + 1)) {
                @Override
                public void addToAttribute(final int index, final NewAttribute attribute) {
                    // Record the selected band offset, including offsets for overlapping cases.
                    attribute.addInteger(1, index);
                }
            });
        }
        final Integral defaultBody = bands.new Integral("B");
        final Union union = bands.new Union("B", new LinkedList<>(cases), Collections.singletonList(defaultBody));
        final Random random = new Random(0);
        final int[] tags = new int[24];
        final int[] defaultValues = new int[tags.length];
        for (int i = 0; i < defaultValues.length; i++) {
            defaultValues[i] = i;
        }
        defaultBody.readBands(input(defaultValues), defaultValues.length);
        for (int iteration = 0; iteration < 12; iteration++) {
            for (int i = 0; i < tags.length; i++) {
                tags[i] = random.nextInt(5);
            }
            union.getUnionTag().readBands(input(tags), tags.length);
            for (int query = 0; query < 2 * tags.length; query++) {
                final int index = query < tags.length ? query : random.nextInt(tags.length);
                final List<Integer> expected = new ArrayList<>();
                expected.add(tags[index]);
                int offset = 0;
                for (final UnionCase unionCase : cases) {
                    if (unionCase.hasTag(tags[index])) {
                        for (int i = 0; i < index; i++) {
                            if (unionCase.hasTag(tags[i])) {
                                offset++;
                            }
                        }
                        expected.add(offset);
                    }
                }
                if (expected.size() == 1) {
                    for (int i = 0; i < index; i++) {
                        final int tag = tags[i];
                        if (cases.stream().noneMatch(unionCase -> unionCase.hasTag(tag))) {
                            offset++;
                        }
                    }
                    expected.add(offset);
                }
                final NewAttribute attribute = newAttribute();
                union.addToAttribute(index, attribute);
                assertBody(attribute, expected.stream().mapToInt(Integer::intValue).toArray());
            }
        }
    }

    @Test
    void testUnionOverlappingCasesPreserveOffsets() throws IOException {
        final Union union = (Union) newBands("TB(1,2)[B](2,3)[B]()[B]").getElement();
        union.readBands(input(1, 3, 2, 3, 9, 10, 11, 30, 31, 32, 90), 5);
        // Preserve the existing cumulative offset when more than one case matches.
        final int[][] expected = { { 1, 10 }, { 3, 30 }, { 2, 11, 32 }, { 3, 32 }, { 9, 90 } };
        for (final int index : new int[] { 0, 1, 2, 3, 4, 2, 0, 3 }) {
            final NewAttribute attribute = newAttribute();
            union.addToAttribute(index, attribute);
            assertBody(attribute, expected[index]);
        }
    }

    @Test
    void testUnionReadAgain() throws IOException {
        final TestBands bands = newBands("TB(1)[B]()[B]");
        assertEquals(0, bands.parseAttributes(input(), 0).size());
        List<Attribute> attributes = bands.parseAttributes(input(9, 1, 9, 10, 90, 91), 3);
        assertBody(attributes.get(0), 9, 90);
        assertBody(attributes.get(1), 1, 10);
        assertBody(attributes.get(2), 9, 91);
        attributes = bands.parseAttributes(input(1, 9, 20, 92), 2);
        assertBody(attributes.get(0), 1, 20);
        assertBody(attributes.get(1), 9, 92);
        assertEquals(0, bands.parseAttributes(input(), 0).size());
    }

    @Test
    void testUnionWithNestedDefaultUnion() throws IOException {
        final List<Attribute> attributes = newBands("TB(1)[B]()[TB(2)[B]()[NB[B]]]")
                .parseAttributes(input(9, 1, 9, 9, 10, 2, 8, 2, 20, 21, 2, 80, 81), 4);
        assertBody(attributes.get(0), 9, 2, 20);
        assertBody(attributes.get(1), 1, 10);
        assertBody(attributes.get(2), 9, 8, 2, 80, 81);
        assertBody(attributes.get(3), 9, 2, 21);
    }

    @ParameterizedTest
    @ValueSource(ints = { 1, 9 })
    void testUnionScaling(final int tag) throws IOException {
        final TestBands bands = newBands("");
        final int[] comparisons = { 0 };
        final UnionCase unionCase = bands.new UnionCase(Collections.singletonList(1)) {
            @Override
            public boolean hasTag(final int value) {
                comparisons[0]++;
                return super.hasTag(value);
            }
        };
        final Union union = bands.new Union("B", Collections.singletonList(unionCase), Collections.emptyList());
        final int count = 1000;
        final byte[] tags = new byte[count];
        Arrays.fill(tags, (byte) tag);
        union.readBands(new ByteArrayInputStream(tags), count);
        final NewAttribute attribute = newAttribute();
        for (int i = 0; i < count; i++) {
            union.addToAttribute(i, attribute);
        }
        assertTrue(comparisons[0] <= 5 * count, "Tag comparisons must grow linearly: " + comparisons[0]);
        final int[] expected = new int[count];
        Arrays.fill(expected, tag);
        assertBody(attribute, expected);
    }
}
