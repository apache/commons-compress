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
package org.apache.commons.compress.harmony.pack200;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.time.Duration;
import java.util.Arrays;
import java.util.stream.Stream;

import org.apache.commons.io.input.BoundedInputStream;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Test for RunCodec
 */
class RunCodecTest {

    static Stream<Arguments> runCodec() {
        return Stream.of(Arguments.of(0, Codec.SIGNED5, Codec.UDELTA5, "Should not allow a k value of 0"),
                Arguments.of(10, null, Codec.UDELTA5, "Should not allow a null codec"), Arguments.of(10, Codec.UDELTA5, null, "Should not allow a null codec"),
                Arguments.of(10, null, null, "Should not allow a null codec"));
    }

    @Test
    void testDecode() throws Exception {
        RunCodec runCodec = new RunCodec(1, Codec.UNSIGNED5, Codec.BYTE1);
        ByteArrayInputStream bais = new ByteArrayInputStream(new byte[] { (byte) 192, 0, (byte) 192, 0 });
        assertEquals(192, runCodec.decode(bais));
        assertEquals(192, runCodec.decode(bais));
        assertEquals(0, runCodec.decode(bais));
        assertEquals(0, bais.available());
        runCodec = new RunCodec(1, Codec.BYTE1, Codec.UNSIGNED5);
        bais = new ByteArrayInputStream(new byte[] { (byte) 192, 0, (byte) 192, 0 });
        assertEquals(192, runCodec.decode(bais));
        assertEquals(0, runCodec.decode(bais));
        assertEquals(192, runCodec.decode(bais));
        assertEquals(0, bais.available());
    }

    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void testDecodeDeltaRunBoundary(final boolean bulk) throws Exception {
        final RunCodec codec = new RunCodec(3, new BHSDCodec(1, 256, 0, 1), new BHSDCodec(2, 1, 1, 1));
        final byte[] encoded = { (byte) 128, (byte) 128, (byte) 128, 1, 1, 1, 1 };
        final int[] expected = { 128, 0, 128, 510, 509, 508, 507 };
        final ByteArrayInputStream in = new ByteArrayInputStream(encoded);
        final int[] actual;
        if (bulk) {
            actual = codec.decodeInts(expected.length, in);
            assertEquals(encoded.length, codec.lastBandLength);
        } else {
            actual = new int[expected.length];
            for (int i = 0; i < actual.length; i++) {
                actual[i] = codec.decode(in);
            }
        }
        assertArrayEquals(expected, actual);
        assertEquals(0, in.available());
    }

    @Test
    void testDecodeInts() throws Exception {
        final int[] band = { 1, -2, -3, 1000, 55, 5, 10, 20 };
        // first 5 of band to be encoded with DELTA5
        final byte[] bytes1 = Codec.DELTA5.encode(new int[] { 1, -2, -3, 1000, 55 });
        // rest of band to be encoded with UNSIGNED5
        final byte[] bytes2 = Codec.UNSIGNED5.encode(new int[] { 5, 10, 20 });
        final byte[] bandEncoded = new byte[bytes1.length + bytes2.length];
        System.arraycopy(bytes1, 0, bandEncoded, 0, bytes1.length);
        System.arraycopy(bytes2, 0, bandEncoded, bytes1.length, bytes2.length);
        final RunCodec runCodec = new RunCodec(5, Codec.DELTA5, Codec.UNSIGNED5);
        final int[] bandDecoded = runCodec.decodeInts(8, new ByteArrayInputStream(bandEncoded));
        assertEquals(band.length, bandDecoded.length);
        for (int i = 0; i < band.length; i++) {
            assertEquals(band[i], bandDecoded[i]);
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void testDecodeLargeDeltaRuns(final boolean bulk) {
        assertTimeoutPreemptively(Duration.ofSeconds(10), () -> {
            final int count = 1_000_000;
            final byte[] encoded = new byte[count];
            Arrays.fill(encoded, 0, count / 2, (byte) 128);
            Arrays.fill(encoded, count / 2, count, (byte) 255);
            final int[] expected = new int[count];
            for (int i = 0; i < count; i++) {
                expected[i] = (i + 1) % 2 * 128;
            }
            final RunCodec codec = new RunCodec(count / 2, new BHSDCodec(1, 256, 0, 1), new BHSDCodec(1, 256, 1, 1));
            final ByteArrayInputStream in = new ByteArrayInputStream(encoded);
            final int[] actual;
            if (bulk) {
                actual = codec.decodeInts(count, in);
            } else {
                actual = new int[count];
                for (int i = 0; i < count; i++) {
                    actual[i] = codec.decode(in);
                }
            }
            assertArrayEquals(expected, actual);
            assertEquals(0, in.available());
        });
    }

    @Test
    void testDecodeLargePopulationDeltaBand() {
        assertTimeoutPreemptively(Duration.ofSeconds(10), () -> {
            final int count = 1_000_000;
            // One BYTE1 value, one favorite and its sentinel, all-unfavored tokens, then the raw delta values.
            final byte[] encoded = new byte[2 * count + 3];
            encoded[1] = 7;
            encoded[2] = 7;
            Arrays.fill(encoded, count + 3, encoded.length, (byte) 128);
            final int[] expected = new int[count + 1];
            for (int i = 1; i < expected.length; i++) {
                expected[i] = i % 2 * 128;
            }
            final PopulationCodec population = new PopulationCodec(Codec.BYTE1, Codec.BYTE1, new BHSDCodec(1, 256, 0, 1));
            final RunCodec codec = new RunCodec(1, Codec.BYTE1, population);
            final ByteArrayInputStream in = new ByteArrayInputStream(encoded);
            assertArrayEquals(expected, codec.decodeInts(expected.length, in));
            assertEquals(0, in.available());
        });
    }

    @Test
    void testDecodePopulationDeltaBand() throws Exception {
        final PopulationCodec population = new PopulationCodec(new BHSDCodec(1, 256, 0, 1), Codec.BYTE1, new BHSDCodec(2, 1, 1, 1));
        final RunCodec codec = new RunCodec(1, Codec.BYTE1, population);
        // Favorites accumulate to 200 and 300; unfavored values accumulate to -1, -2, and -3.
        final byte[] encoded = { 42, (byte) 200, 100, 0, 1, 2, 0, 0, 2, 1, 0, 1, 1, 1 };
        final int[] expected = { 42, 200, 44, 510, 509, 44, 200, 508 };
        final ByteArrayInputStream in = new ByteArrayInputStream(encoded);
        assertArrayEquals(expected, codec.decodeInts(expected.length, in));
        assertEquals(0, in.available());
    }

    @Test
    void testDecodePreservesOverflowChecks() throws Exception {
        final BHSDCodec delta = new BHSDCodec(4, 204, 1, 1);
        assertThrows(Pack200Exception.class, () -> new RunCodec(1, delta, Codec.BYTE1).decode(new ByteArrayInputStream(new byte[] { 1 })));
        assertThrows(Pack200Exception.class, () -> new RunCodec(1, delta, Codec.BYTE1).decodeInts(2, new ByteArrayInputStream(new byte[] { 1, 0 })));
        final PopulationCodec population = new PopulationCodec(Codec.BYTE1, Codec.BYTE1, delta);
        assertThrows(Pack200Exception.class,
                () -> new RunCodec(1, Codec.BYTE1, population).decodeInts(2, new ByteArrayInputStream(new byte[] { 0, 7, 7, 0, 1 })));
    }

    @Test
    void testDecodeIntsWithExactInputBound() throws Exception {
        final RunCodec codec = new RunCodec(1, Codec.BYTE1, new RunCodec(1, Codec.BYTE1, Codec.BYTE1));
        try (BoundedInputStream in = BoundedInputStream.builder().setInputStream(new ByteArrayInputStream(new byte[] { 1, 2, 3 })).setMaxCount(3).get()) {
            assertArrayEquals(new int[] { 1, 2, 3 }, codec.decodeInts(3, in));
            assertEquals(3, codec.lastBandLength);
            assertEquals(2, codec.getBCodec().lastBandLength);
        }
    }

    @ParameterizedTest
    @ValueSource(ints = { -1, 0, 1, 2 })
    void testDecodeRejectsInvalidBandLength(final int length) throws Exception {
        final RunCodec codec = new RunCodec(2, Codec.BYTE1, Codec.BYTE1);
        assertThrows(Pack200Exception.class, () -> codec.decodeInts(length, new ByteArrayInputStream(new byte[] { 1, 2, 3 })));
    }

    @Test
    void testDecodeRejectsInvalidNestedBandLength() throws Exception {
        final RunCodec codec = new RunCodec(1, Codec.BYTE1, new RunCodec(2, Codec.BYTE1, Codec.BYTE1));
        assertThrows(Pack200Exception.class, () -> codec.decodeInts(3, new ByteArrayInputStream(new byte[] { 1, 2, 3 })));
    }

    @Test
    void testRunSubclassDecodingPreserved() throws Exception {
        final RunCodec custom = new RunCodec(1, Codec.BYTE1, Codec.BYTE1) {
            @Override
            public int decode(final InputStream in, final long last) {
                return 42;
            }

            @Override
            public int[] decodeInts(final int n, final InputStream in) {
                final int[] result = new int[n];
                Arrays.fill(result, 42);
                return result;
            }
        };
        final RunCodec scalar = new RunCodec(1, Codec.BYTE1, custom);
        final ByteArrayInputStream in = new ByteArrayInputStream(new byte[] { 7 });
        assertEquals(7, scalar.decode(in));
        assertEquals(42, scalar.decode(in));
        assertEquals(42, scalar.decode(in));
        final RunCodec bulk = new RunCodec(1, Codec.BYTE1, custom);
        assertArrayEquals(new int[] { 7, 42, 42 }, bulk.decodeInts(3, new ByteArrayInputStream(new byte[] { 7 })));
    }

    @Test
    void testEncodeSingleValue() {
        assertThrows(Pack200Exception.class, () -> new RunCodec(10, Codec.SIGNED5, Codec.UDELTA5).encode(5),
                "Should not allow a single value to be encoded as we don't know which codec to use");
        assertThrows(Pack200Exception.class, () -> new RunCodec(10, Codec.SIGNED5, Codec.UDELTA5).encode(5, 8),
                "Should not allow a single value to be encoded as we don't know which codec to use");
    }

    @Test
    void testNestedPopulationCodec() throws Exception {
        final int[] band = { 11, 12, 33, 4000, -555, 5, 10, 20, 10, 3, 20, 20, 20, 10, 10, 999, 20, 789, 10, 10, 355, 12345 };
        // first 5 of band to be encoded with DELTA5
        final byte[] bytes1 = Codec.DELTA5.encode(new int[] { 11, 12, 33, 4000, -555 });
        // rest of band to be encoded with a PopulationCodec
        final PopulationCodec popCodec = new PopulationCodec(Codec.UNSIGNED5, Codec.BYTE1, Codec.UNSIGNED5);
        final byte[] bytes2 = popCodec.encode(new int[] { 10, 20 }, new int[] { 0, 1, 2, 1, 0, 2, 2, 2, 1, 1, 0, 2, 0, 1, 1, 0, 0 },
                new int[] { 5, 3, 999, 789, 355, 12345 });
        final byte[] bandEncoded = new byte[bytes1.length + bytes2.length];
        System.arraycopy(bytes1, 0, bandEncoded, 0, bytes1.length);
        System.arraycopy(bytes2, 0, bandEncoded, bytes1.length, bytes2.length);
        final RunCodec runCodec = new RunCodec(5, Codec.DELTA5, new PopulationCodec(Codec.UNSIGNED5, Codec.BYTE1, Codec.UNSIGNED5));
        final int[] bandDecoded = runCodec.decodeInts(band.length, new ByteArrayInputStream(bandEncoded));
        assertEquals(band.length, bandDecoded.length);
        for (int i = 0; i < band.length; i++) {
            assertEquals(band[i], bandDecoded[i]);
        }
    }

    @Test
    void testNestedRunCodec() throws Exception {
        final int[] band = { 1, 2, 3, 10, 20, 30, 100, 200, 300 };
        // first 3 of band to be encoded with UDELTA5
        final byte[] bytes1 = Codec.UDELTA5.encode(new int[] { 1, 2, 3 });
        // rest of band to be encoded with a RunCodec
        final byte[] bytes2 = Codec.BYTE1.encode(new int[] { 10, 20, 30 });
        final byte[] bytes3 = Codec.UNSIGNED5.encode(new int[] { 100, 200, 300 });
        final byte[] bandEncoded = new byte[bytes1.length + bytes2.length + bytes3.length];
        System.arraycopy(bytes1, 0, bandEncoded, 0, bytes1.length);
        System.arraycopy(bytes2, 0, bandEncoded, bytes1.length, bytes2.length);
        System.arraycopy(bytes3, 0, bandEncoded, bytes1.length + bytes2.length, bytes3.length);
        final RunCodec runCodec = new RunCodec(3, Codec.UDELTA5, new RunCodec(3, Codec.BYTE1, Codec.UNSIGNED5));
        final int[] bandDecoded = runCodec.decodeInts(9, new ByteArrayInputStream(bandEncoded));
        assertEquals(band.length, bandDecoded.length);
        for (int i = 0; i < band.length; i++) {
            assertEquals(band[i], bandDecoded[i]);
        }
    }

    @Disabled
    @Test
    void testPopulationCodecDecodeIntsOverflow() throws Exception {
        final byte[] bytes1 = Codec.DELTA5.encode(new int[] { 11, 12, 33, 4000, -555 });
        final PopulationCodec popCodec = new PopulationCodec(Codec.UNSIGNED5, Codec.BYTE1, Codec.UNSIGNED5);
        final byte[] bytes2 = popCodec.encode(new int[] { 10, 20 }, new int[] { 0, 1, 2, 1, 0, 2, 2, 2, 1, 1, 0, 2, 0, 1, 1, 0, 0 },
                new int[] { 5, 3, 999, 789, 355, 12345 });
        final byte[] bandEncoded = new byte[bytes1.length + bytes2.length];

        // Should only throw an IOException and not an OutOfMemoryError
        assertThrows(IOException.class, () -> popCodec.decodeInts(Integer.MAX_VALUE - 1, new ByteArrayInputStream(bandEncoded)));
    }

    @Test
    void testPopulationWithDeltaRunCodec() throws Exception {
        final RunCodec run = new RunCodec(3, new BHSDCodec(1, 256, 0, 1), new BHSDCodec(2, 1, 1, 1));
        final PopulationCodec codec = new PopulationCodec(Codec.BYTE1, Codec.BYTE1, run);
        final byte[] encoded = { 7, 7, 0, 0, 0, 0, 0, (byte) 128, (byte) 128, (byte) 128, 1, 1 };
        final int[] expected = { 128, 0, 128, 510, 509 };
        final ByteArrayInputStream in = new ByteArrayInputStream(encoded);
        assertArrayEquals(expected, codec.decodeInts(expected.length, in));
        assertEquals(0, in.available());
    }

    @ParameterizedTest
    @MethodSource("runCodec")
    void testRunCodec(final int k, final Codec aCodec, final Codec bCodec, final String failureMessage) {
        assertThrows(Pack200Exception.class, () -> new RunCodec(k, aCodec, bCodec), failureMessage);
    }

    @Disabled
    @Test
    void testRunCodecDecodeIntsOverflow() throws Exception {
        final byte[] bytes1 = Codec.DELTA5.encode(new int[] { 1, -2, -3, 1000, 55 });
        final byte[] bytes2 = Codec.UNSIGNED5.encode(new int[] { 5, 10, 20 });
        final byte[] bandEncoded = new byte[bytes1.length + bytes2.length];
        System.arraycopy(bytes1, 0, bandEncoded, 0, bytes1.length);
        System.arraycopy(bytes2, 0, bandEncoded, bytes1.length, bytes2.length);
        final RunCodec runCodec = new RunCodec(5, Codec.DELTA5, Codec.UNSIGNED5);

        // Should only throw an IOException and not an OutOfMemoryError
        assertThrows(IOException.class, () -> runCodec.decodeInts(Integer.MAX_VALUE - 1, new ByteArrayInputStream(bandEncoded)));
        assertThrows(IOException.class, () -> runCodec.decodeInts(Integer.MAX_VALUE - 1, new ByteArrayInputStream(bandEncoded), 1));
    }

    @Test
    void testToString() throws Pack200Exception {
        final RunCodec runCodec = new RunCodec(3, Codec.UNSIGNED5, Codec.BYTE1);
        assertEquals("RunCodec[k=" + 3 + ";aCodec=" + Codec.UNSIGNED5 + "bCodec=" + Codec.BYTE1 + "]", runCodec.toString());
    }
}
