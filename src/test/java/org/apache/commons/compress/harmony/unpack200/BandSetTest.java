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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.time.Duration;
import java.util.Arrays;

import org.apache.commons.compress.harmony.pack200.BHSDCodec;
import org.apache.commons.compress.harmony.pack200.Codec;
import org.apache.commons.compress.harmony.pack200.Pack200Exception;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class BandSetTest {

    public class MockSegment extends Segment {

        private final byte[] bandHeaders;

        MockSegment(final byte... bandHeaders) {
            this.bandHeaders = bandHeaders;
        }

        @Override
        public SegmentHeader getSegmentHeader() {
            return new SegmentHeader(this) {
                @Override
                public InputStream getBandHeadersInputStream() {
                    return new ByteArrayInputStream(bandHeaders);
                }
            };
        }
    }

    private final BandSet bandSet = newBandSet();

    private BandSet newBandSet(final byte... bandHeaders) {
        return new BandSet(new MockSegment(bandHeaders)) {

            @Override
            public void read(final InputStream inputStream) throws IOException, Pack200Exception {
            }

            @Override
            public void unpack() throws IOException, Pack200Exception {
            }
        };
    }

    @Test
    void testDecodeBandInt() throws IOException, Pack200Exception {
        final BHSDCodec codec = Codec.BYTE1;
        final byte[] bytes = { (byte) 3, (byte) 56, (byte) 122, (byte) 78 };
        final InputStream in = new ByteArrayInputStream(bytes);
        final int[] ints = bandSet.decodeBandInt("Test Band", in, codec, 4);
        for (int i = 0; i < ints.length; i++) {
            assertEquals(ints[i], bytes[i], "Wrong value in position " + i);
        }
    }

    @Test
    void testDecodeBandIntRejectsNegativeCount() {
        final BHSDCodec codec = Codec.BYTE1;
        // A per-element count decoded from a signed band can be negative. It must be rejected the
        // same way the scalar decodeBandInt(..., int) overload rejects count < 0, instead of
        // reaching new int[]/new long[]/new String[] and surfacing a NegativeArraySizeException.
        assertThrows(Pack200Exception.class,
                () -> bandSet.decodeBandInt("Test", new ByteArrayInputStream(new byte[0]), codec, new int[] { -1, 1 }));
        assertThrows(Pack200Exception.class,
                () -> bandSet.parseFlags("Test", new ByteArrayInputStream(new byte[0]), new int[] { -1, 1 }, codec, false));
        assertThrows(Pack200Exception.class,
                () -> bandSet.parseReferences("Test", new ByteArrayInputStream(new byte[0]), codec, new int[] { -1, 1 }, new String[] { "a" }));
    }

    @Test
    void testDecodeDefaultDeltaBand() throws Exception {
        final BHSDCodec codec = new BHSDCodec(2, 1, 1, 1);
        final ByteArrayInputStream in = new ByteArrayInputStream(new byte[] { 1, 1, 1 });
        assertArrayEquals(new int[] { 510, 509, 508 }, bandSet.decodeBandInt("Test", in, codec, 3));
        assertEquals(0, in.available());
    }

    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void testDecodeLargeCustomDeltaBand(final boolean signedDefault) {
        assertTimeoutPreemptively(Duration.ofSeconds(10), () -> {
            final int count = 1_000_000;
            final BHSDCodec defaultCodec = signedDefault ? Codec.SIGNED5 : Codec.UNSIGNED5;
            final ByteArrayOutputStream encoded = new ByteArrayOutputStream();
            encoded.write(defaultCodec.encode(signedDefault ? -117 : defaultCodec.getL() + 116));
            final byte[] deltas = new byte[count];
            Arrays.fill(deltas, (byte) 128);
            encoded.write(deltas);
            final int[] expected = new int[count];
            for (int i = 0; i < count; i++) {
                expected[i] = (i + 1) % 2 * 128;
            }
            // Specifier 116 reads a custom (1,256,0,1) codec from band_headers.
            final BandSet customBandSet = newBandSet((byte) 1, (byte) 255);
            final ByteArrayInputStream in = new ByteArrayInputStream(encoded.toByteArray());
            assertArrayEquals(expected, customBandSet.decodeBandInt("Test", in, defaultCodec, count));
            assertEquals(0, in.available());
        });
    }

    @Test
    void testDecodeLargePopulationDeltaBand() {
        assertTimeoutPreemptively(Duration.ofSeconds(10), () -> {
            final int count = 1_000_000;
            final ByteArrayOutputStream encoded = new ByteArrayOutputStream();
            encoded.write(Codec.SIGNED5.encode(-142));
            // One favorite and its sentinel, all-unfavored tokens, then unsigned deltas of 128.
            final byte[] population = new byte[2 * count + 2];
            population[0] = 7;
            population[1] = 7;
            Arrays.fill(population, count + 2, population.length, (byte) 128);
            encoded.write(population);
            final int[] expected = new int[count];
            for (int i = 0; i < count; i++) {
                expected[i] = (i + 1) % 2 * 128;
            }
            // Specifier 141: BYTE1 favorites and tokens, custom (1,256,0,1) unfavored values.
            final BandSet populationBandSet = newBandSet((byte) 1, (byte) 1, (byte) 116, (byte) 1, (byte) 255);
            final ByteArrayInputStream in = new ByteArrayInputStream(encoded.toByteArray());
            assertArrayEquals(expected, populationBandSet.decodeBandInt("Test", in, Codec.SIGNED5, count));
            assertEquals(0, in.available());
        });
    }

    @Test
    void testDecodePopulationDeltaBand() throws Exception {
        // Specifier 141: custom (1,256,0,1) favorites, BYTE1 tokens, custom (2,1,1,1) unfavored values.
        final BandSet populationBandSet = newBandSet((byte) 116, (byte) 1, (byte) 255, (byte) 1, (byte) 116, (byte) 11, (byte) 0);
        final ByteArrayOutputStream encoded = new ByteArrayOutputStream();
        encoded.write(Codec.SIGNED5.encode(-142));
        encoded.write(new byte[] { (byte) 200, 100, 0, 1, 2, 0, 0, 2, 1, 0, 1, 1, 1 });
        final int[] expected = { 200, 44, 510, 509, 44, 200, 508 };
        final ByteArrayInputStream in = new ByteArrayInputStream(encoded.toByteArray());
        assertArrayEquals(expected, populationBandSet.decodeBandInt("Test", in, Codec.SIGNED5, expected.length));
        assertEquals(0, in.available());
    }

    @Test
    void testDecodePopulationDeltaBandPreservesOverflowChecks() throws Exception {
        final BandSet populationBandSet = newBandSet((byte) 1, (byte) 1, (byte) 116, (byte) 27, (byte) 203);
        final ByteArrayOutputStream encoded = new ByteArrayOutputStream();
        encoded.write(Codec.SIGNED5.encode(-142));
        encoded.write(new byte[] { 7, 7, 0, 1 });
        assertThrows(Pack200Exception.class,
                () -> populationBandSet.decodeBandInt("Test", new ByteArrayInputStream(encoded.toByteArray()), Codec.SIGNED5, 1));
    }

    @Test
    void testGetReferencesRejectsOutOfRangeIndex() throws Exception {
        // getReferences resolves band-decoded indices into a constant-pool array. An index at or past the
        // end of that array must be rejected the same way the sibling parseReferences rejects it, instead of
        // reaching reference[index] and surfacing an ArrayIndexOutOfBoundsException that escapes the declared
        // Pack200Exception contract.
        final String[] reference = { "a", "b" };
        assertThrows(Pack200Exception.class, () -> bandSet.getReferences(new int[] { 2 }, reference));
        assertThrows(Pack200Exception.class, () -> bandSet.getReferences(new int[] { -1 }, reference));
        assertThrows(Pack200Exception.class, () -> bandSet.getReferences(new int[][] { { 2 } }, reference));
        // A valid index still resolves.
        assertEquals("b", bandSet.getReferences(new int[] { 1 }, reference)[0]);
    }

    @Test
    void testParseCPUTF8AndSignatureReferencesRejectNegativeCount() {
        final BHSDCodec codec = Codec.BYTE1;
        // The int[] overloads of parseCPUTF8References and parseCPSignatureReferences size each sub-array straight
        // from a per-entry count. A count decoded through a signed band can be negative, so it must be rejected
        // here the same way decodeBandInt/parseFlags/parseReferences reject it, instead of reaching new CPUTF8[-1]
        // and surfacing a NegativeArraySizeException that escapes the declared Pack200Exception contract.
        assertThrows(Pack200Exception.class,
                () -> bandSet.parseCPUTF8References("Test", new ByteArrayInputStream(new byte[0]), codec, new int[] { -1, 1 }));
        assertThrows(Pack200Exception.class,
                () -> bandSet.parseCPSignatureReferences("Test", new ByteArrayInputStream(new byte[0]), codec, new int[] { -1, 1 }));
    }

    @Test
    @Disabled("TODO: Implement")
    void testParseFlags1() {

    }

    @Test
    @Disabled("TODO: Implement")
    void testParseFlags2() {

    }

    @Test
    @Disabled("TODO: Implement")
    void testParseFlags3() {

    }

    @Test
    @Disabled("TODO: Implement")
    void testParseReferences1() {

    }

    @Test
    @Disabled("TODO: Implement")
    void testParseReferences2() {

    }

}
