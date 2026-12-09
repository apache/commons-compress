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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.Objects;
import java.util.stream.IntStream;

import org.apache.commons.compress.harmony.pack200.Codec;
import org.apache.commons.compress.harmony.pack200.Pack200Exception;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Tests resolution of local InnerClasses entries against the segment-wide tuples.
 */
class ClassBandsInnerClassesTest extends AbstractBandsTest {

    /**
     * Counts tuple-name accesses so the complexity regression does not depend on execution time.
     */
    private static final class CountingIcTuple extends IcTuple {
        private int nameReads;

        CountingIcTuple(final String name, final int index) {
            super(name, 1, null, null, index, -1, -1, index);
        }

        @Override
        public String getC() {
            nameReads++;
            return super.getC();
        }
    }

    /**
     * Supplies only the constants needed by classes with no fields or methods.
     */
    private final class InnerClassesCpBands extends CpBands {
        InnerClassesCpBands(final Segment segment) {
            super(segment);
        }

        @Override
        public String[] getCpClass() {
            return cpClasses;
        }

        @Override
        public String[] getCpDescriptor() {
            return new String[0];
        }

        @Override
        public String[] getCpUTF8() {
            return cpUtf8;
        }
    }

    /**
     * Supplies global tuples without unpacking them before the class bands are read.
     */
    private final class InnerClassesSegment extends MockSegment {
        @Override
        protected CpBands getCpBands() {
            return new InnerClassesCpBands(this);
        }

        @Override
        protected IcBands getIcBands() {
            return new IcBands(this) {
                @Override
                public IcTuple[] getIcTuples() {
                    return globalTuples;
                }
            };
        }
    }

    private String[] cpClasses = { "Host", "java/lang/Object", "Outer$First", "Outer$Last", "Outer$Missing", "ExplicitOuter" };
    private final String[] cpUtf8 = { "", "ExplicitInner" };
    private IcTuple[] globalTuples = IcTuple.EMPTY_ARRAY;

    /**
     * Encodes class bands with no members and optional local inner-class entries.
     *
     * @param references Local class references; a null row omits the InnerClasses attribute.
     * @param flags Local inner-class flags, with the same row lengths as the references.
     * @param outerReferences Explicit outer-class references for nonzero flags.
     * @param nameReferences Explicit simple-name references for nonzero flags.
     * @return The encoded class bands.
     * @throws IOException if encoding fails.
     * @throws Pack200Exception if encoding fails.
     */
    private byte[] encodeClasses(final int[][] references, final int[][] flags, final int[] outerReferences, final int[] nameReferences)
            throws IOException, Pack200Exception {
        final int count = references.length;
        final int[] zeros = new int[count];
        final int[] superClasses = new int[count];
        Arrays.fill(superClasses, 1);
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(Codec.DELTA5.encode(zeros)); // class_this: Host.
        out.write(Codec.DELTA5.encode(superClasses)); // class_super: java/lang/Object.
        out.write(Codec.DELTA5.encode(zeros)); // class_interface_count.
        out.write(Codec.DELTA5.encode(zeros)); // class_field_count.
        out.write(Codec.DELTA5.encode(zeros)); // class_method_count.
        out.write(Codec.UNSIGNED5.encode(Arrays.stream(references).mapToInt(row -> row == null ? 0 : 1 << 23).toArray()));
        out.write(Codec.UNSIGNED5.encode(Arrays.stream(references).filter(Objects::nonNull).mapToInt(row -> row.length).toArray()));
        out.write(Codec.UNSIGNED5.encode(Arrays.stream(references).filter(Objects::nonNull).flatMapToInt(Arrays::stream).toArray()));
        out.write(Codec.UNSIGNED5.encode(Arrays.stream(flags).filter(Objects::nonNull).flatMapToInt(Arrays::stream).toArray()));
        out.write(Codec.UNSIGNED5.encode(outerReferences));
        out.write(Codec.UNSIGNED5.encode(nameReferences));
        return out.toByteArray();
    }

    /**
     * Reads local inner-class bands using the supplied global tuples and constants.
     *
     * @param references Local class references; a null row omits the InnerClasses attribute.
     * @param flags Local inner-class flags.
     * @param outerReferences Explicit outer-class references.
     * @param nameReferences Explicit simple-name references.
     * @return The parsed class bands.
     * @throws IOException if parsing or encoding fails.
     * @throws Pack200Exception if parsing or encoding fails.
     */
    private ClassBands readClasses(final int[][] references, final int[][] flags, final int[] outerReferences, final int[] nameReferences)
            throws IOException, Pack200Exception {
        numClasses = references.length;
        final ClassBands bands = new ClassBands(new InnerClassesSegment());
        bands.read(new ByteArrayInputStream(encodeClasses(references, flags, outerReferences, nameReferences)));
        return bands;
    }

    @Test
    void testDuplicateClassNamesUseFirstTuple() throws Exception {
        globalTuples = new IcTuple[] {
                new IcTuple(cpClasses[2], 0, null, null, 2, -1, -1, 0),
                new IcTuple(cpClasses[2], IcTuple.NESTED_CLASS_FLAG | 2, "Other", "Second", 2, 5, 1, 1)
        };
        final IcTuple tuple = readClasses(new int[][] { { 2, 2 } }, new int[][] { { 0, 0 } }, new int[0], new int[0]).getIcLocal()[0][1];
        assertEquals(cpClasses[2], tuple.getC());
        assertEquals(0, tuple.getF());
        assertNull(tuple.getC2());
        assertNull(tuple.getN());
    }

    @Test
    void testEmptyGlobalTuples() throws Exception {
        final IcTuple tuple = readClasses(new int[][] { { 2 } }, new int[][] { { 0 } }, new int[0], new int[0]).getIcLocal()[0][0];
        assertEquals(cpClasses[2], tuple.getC());
        assertEquals(0, tuple.getF());
        assertNull(tuple.getC2());
        assertNull(tuple.getN());
    }

    @Test
    void testExplicitEntriesDoNotScanGlobalTuples() throws Exception {
        final CountingIcTuple global = new CountingIcTuple(cpClasses[2], 2);
        globalTuples = new IcTuple[] { global };
        final IcTuple tuple = readClasses(new int[][] { { 2 } }, new int[][] { { IcTuple.NESTED_CLASS_FLAG | 2 } }, new int[] { 5 }, new int[] { 1 })
                .getIcLocal()[0][0];
        assertEquals(IcTuple.NESTED_CLASS_FLAG | 2, tuple.getF());
        assertEquals(cpClasses[5], tuple.getC2());
        assertEquals(cpUtf8[1], tuple.getN());
        assertEquals(5, tuple.outerClassIndex());
        assertEquals(1, tuple.simpleClassNameIndex());
        assertEquals(0, global.nameReads);
    }

    @Test
    void testHashCollisionsUseDistinctNames() throws Exception {
        cpClasses[2] = "Outer$Aa";
        cpClasses[3] = "Outer$BB";
        assertEquals(cpClasses[2].hashCode(), cpClasses[3].hashCode());
        globalTuples = new IcTuple[] {
                new IcTuple(cpClasses[2], 1, null, null, 2, -1, -1, 0),
                new IcTuple(cpClasses[3], 2, null, null, 3, -1, -1, 1)
        };
        final IcTuple[] tuples = readClasses(new int[][] { { 2, 3 } }, new int[][] { { 0, 0 } }, new int[0], new int[0]).getIcLocal()[0];
        assertEquals(cpClasses[2], tuples[0].getC());
        assertEquals(1, tuples[0].getF());
        assertEquals(cpClasses[3], tuples[1].getC());
        assertEquals(2, tuples[1].getF());
    }

    @Test
    void testMatchesFirstAndLastTuplesAndLeavesMissingDefaults() throws Exception {
        globalTuples = new IcTuple[] {
                new IcTuple(cpClasses[2], 1, null, null, 2, -1, -1, 0),
                new IcTuple(cpClasses[3], 2, null, null, 3, -1, -1, 1)
        };
        final IcTuple[] tuples = readClasses(new int[][] { { 3, 4, 2, 3 } }, new int[][] { { 0, 0, 0, 0 } }, new int[0], new int[0]).getIcLocal()[0];
        assertEquals(4, tuples.length);
        final int[] references = { 3, 4, 2, 3 };
        final int[] expectedFlags = { 2, 0, 1, 2 };
        for (int i = 0; i < tuples.length; i++) {
            assertEquals(cpClasses[references[i]], tuples[i].getC());
            assertEquals(expectedFlags[i], tuples[i].getF());
            assertEquals(references[i], tuples[i].thisClassIndex());
            assertEquals(i, tuples[i].getTupleIndex());
            assertNull(tuples[i].getC2());
            assertNull(tuples[i].getN());
        }
    }

    @Test
    void testMixedExplicitAndInferredEntriesAcrossClasses() throws Exception {
        globalTuples = new IcTuple[] { new IcTuple(cpClasses[2], 1, null, null, 2, -1, -1, 0) };
        final int explicitFlags = IcTuple.NESTED_CLASS_FLAG | 2;
        final IcTuple[][] tuples = readClasses(new int[][] { { 2, 2 }, null, { 2, 2 } },
                new int[][] { { explicitFlags, 0 }, null, { 0, explicitFlags } }, new int[] { 5, 0 }, new int[] { 1, 1 }).getIcLocal();
        assertEquals(cpClasses[5], tuples[0][0].getC2());
        assertEquals(cpUtf8[1], tuples[0][0].getN());
        assertEquals(explicitFlags, tuples[0][0].getF());
        assertEquals(1, tuples[0][1].getF());
        assertNull(tuples[1]);
        assertEquals(1, tuples[2][0].getF());
        assertEquals(cpClasses[0], tuples[2][1].getC2());
        assertEquals(cpUtf8[1], tuples[2][1].getN());
        assertEquals(explicitFlags, tuples[2][1].getF());
    }

    @Test
    void testNoLocalEntriesDoNotScanGlobalTuples() throws Exception {
        final CountingIcTuple global = new CountingIcTuple(cpClasses[2], 2);
        globalTuples = new IcTuple[] { global };
        final IcTuple[][] tuples = readClasses(new int[][] { null, {} }, new int[][] { null, {} }, new int[0], new int[0]).getIcLocal();
        assertNull(tuples[0]);
        assertEquals(0, tuples[1].length);
        assertEquals(0, global.nameReads);
    }

    @Test
    void testRawClassNameResolvesExplicitGlobalTuple() throws Exception {
        globalTuples = new IcTuple[] { new IcTuple(cpClasses[2], IcTuple.NESTED_CLASS_FLAG | 1, "DifferentOuter", "DifferentInner", 2, 5, 1, 0) };
        final IcTuple tuple = readClasses(new int[][] { { 2 } }, new int[][] { { 0 } }, new int[0], new int[0]).getIcLocal()[0][0];
        assertEquals(cpClasses[2], tuple.getC());
        assertEquals(IcTuple.NESTED_CLASS_FLAG | 1, tuple.getF());
        assertEquals("DifferentOuter", tuple.getC2());
        assertEquals("DifferentInner", tuple.getN());
        // Local indices retain the original inferred-entry defaults.
        assertEquals(-1, tuple.outerClassIndex());
        assertEquals(-1, tuple.simpleClassNameIndex());
    }

    @Test
    void testRepeatedReadUsesCurrentGlobalTuples() throws Exception {
        globalTuples = new IcTuple[] { new IcTuple(cpClasses[2], 1, null, null, 2, -1, -1, 0) };
        final int[][] references = { { 2 } };
        final int[][] flags = { { 0 } };
        final ClassBands bands = readClasses(references, flags, new int[0], new int[0]);
        assertEquals(1, bands.getIcLocal()[0][0].getF());
        globalTuples = new IcTuple[] { new IcTuple(cpClasses[2], 2, null, null, 2, -1, -1, 0) };
        bands.read(new ByteArrayInputStream(encodeClasses(references, flags, new int[0], new int[0])));
        assertEquals(2, bands.getIcLocal()[0][0].getF());
    }

    /**
     * Bounds global tuple traversal across both entries and classes, including repeated misses.
     *
     * @param missing Whether all local references are absent from the global tuples.
     * @throws Exception if parsing or encoding fails.
     */
    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void testTupleLookupWorkIsLinear(final boolean missing) throws Exception {
        final int count = 1024;
        cpClasses = new String[count + 3];
        cpClasses[0] = "Host";
        cpClasses[1] = "java/lang/Object";
        cpClasses[count + 2] = "Outer$Missing";
        final CountingIcTuple[] tuples = new CountingIcTuple[count];
        for (int i = 0; i < count; i++) {
            cpClasses[i + 2] = "Outer$Inner" + i;
            tuples[i] = new CountingIcTuple(cpClasses[i + 2], i + 2);
        }
        globalTuples = tuples;
        final int[][] references = new int[count][];
        final int[][] flags = new int[count][];
        for (int i = 0; i < count; i++) {
            references[i] = new int[] { missing ? count + 2 : i + 2, missing ? count + 2 : count + 1 };
            flags[i] = new int[2];
        }
        final IcTuple[][] local = readClasses(references, flags, new int[0], new int[0]).getIcLocal();
        for (int i = 0; i < count; i++) {
            assertEquals(cpClasses[references[i][0]], local[i][0].getC());
            assertEquals(cpClasses[references[i][1]], local[i][1].getC());
            assertEquals(missing ? 0 : 1, local[i][0].getF());
            assertEquals(missing ? 0 : 1, local[i][1].getF());
        }
        final int nameReads = IntStream.range(0, count).map(i -> tuples[i].nameReads).sum();
        assertTrue(nameReads <= 2 * count, () -> "Expected linear tuple traversal, but read " + nameReads + " names");
    }
}
