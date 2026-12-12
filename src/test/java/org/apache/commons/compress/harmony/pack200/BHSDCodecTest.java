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
import static org.junit.jupiter.api.Assertions.fail;

import java.io.ByteArrayInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.time.Duration;
import java.util.Arrays;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Tests for BHSDCodec
 */
class BHSDCodecTest {

    private static void assertNormalizationMatchesIteration(final BHSDCodec codec, final int value) throws Pack200Exception {
        // Compare with the previous implementation using values at most a few cardinalities outside the range.
        int expected = value;
        try {
            while (expected > codec.largest()) {
                expected -= codec.cardinality();
            }
            while (expected < codec.smallest()) {
                expected = Pack200Exception.addExact(expected, codec.cardinality());
            }
        } catch (final Pack200Exception e) {
            assertThrows(Pack200Exception.class, () -> codec.normalize(value), () -> codec + ": " + value);
            return;
        }
        assertEquals(expected, codec.normalize(value), () -> codec + ": " + value);
    }

    static Stream<Arguments> encodeDecodeRange() {
        return IntStream.range(1, 116).mapToObj(Arguments::of);
    }

    @Test
    void testDecodeEmptyDeltaBand() throws Exception {
        final BHSDCodec codec = new BHSDCodec(1, 256, 0, 1);
        assertArrayEquals(new int[0], codec.decodeInts(0, new ByteArrayInputStream(new byte[0])));
        assertArrayEquals(new int[] { 255 }, codec.decodeInts(0, new ByteArrayInputStream(new byte[0]), -1));
        assertArrayEquals(new int[] { 0 }, codec.decodeInts(0, new ByteArrayInputStream(new byte[0]), Integer.MIN_VALUE));
        assertArrayEquals(new int[] { 255 }, codec.decodeInts(0, new ByteArrayInputStream(new byte[0]), Integer.MAX_VALUE));
    }

    @ParameterizedTest
    @CsvSource({ "0, 128, 128", "1, 255, -128", "2, 255, -64" })
    void testDecodeLargeDeltaBand(final int sign, final int encodedDelta, final int delta) {
        // Repeated adjustment would require hundreds of billions of iterations. Allow ample time for slow CI machines.
        assertTimeoutPreemptively(Duration.ofSeconds(10), () -> {
            final int count = 1_000_000;
            final byte[] encoded = new byte[count];
            Arrays.fill(encoded, (byte) encodedDelta);
            final int[] expected = new int[count];
            for (int i = 0; i < count; i++) {
                expected[i] = (i + 1) * delta & 255;
            }
            final BHSDCodec codec = new BHSDCodec(1, 256, sign, 1);
            final ByteArrayInputStream in = new ByteArrayInputStream(encoded);
            assertArrayEquals(expected, codec.decodeInts(count, in));
            assertEquals(count, codec.lastBandLength);
            assertEquals(0, in.available());

            final ByteArrayInputStream remaining = new ByteArrayInputStream(encoded, 1, count - 1);
            assertArrayEquals(expected, codec.decodeInts(count - 1, remaining, delta));
            assertEquals(0, remaining.available());
        });
    }

    @Test
    void testDecodeNonDeltaBand() throws Exception {
        final BHSDCodec codec = new BHSDCodec(1, 256, 1);
        assertArrayEquals(new int[] { -128, -128 }, codec.decodeInts(2, new ByteArrayInputStream(new byte[] { (byte) 255, (byte) 255 })));
        assertArrayEquals(new int[] { -128, -128 }, codec.decodeInts(1, new ByteArrayInputStream(new byte[] { (byte) 255 }), -128));
    }

    @Test
    void testDeltaEncodings() throws IOException, Pack200Exception {
        final Codec c = Codec.UDELTA5;
        final int[] sequence = { 0, 2, 4, 2, 2, 4 };
        final byte[] encoded = c.encode(sequence);
        final int[] decoded = c.decodeInts(6, new ByteArrayInputStream(encoded));
        for (int i = 0; i < decoded.length; i++) {
            assertEquals(sequence[i], decoded[i]);
        }
    }

    @ParameterizedTest
    @MethodSource("encodeDecodeRange")
    void testEncodeDecode(final int i) throws IOException, Pack200Exception {
        final BHSDCodec codec = (BHSDCodec) CodecEncoding.getCodec(i, null, null);

        if (!codec.isDelta()) {
            // Test encode-decode with a selection of numbers within the
            // range of the codec
            final long largest = codec.largest();
            long smallest = codec.isSigned() ? codec.smallest() : 0;
            if (smallest < Integer.MIN_VALUE) {
                smallest = Integer.MIN_VALUE;
            }
            final long difference = (largest - smallest) / 4;
            for (long j = smallest; j <= largest; j += difference) {
                if (j > Integer.MAX_VALUE) {
                    break;
                }
                final byte[] encoded = codec.encode((int) j, 0);
                long decoded = 0;
                try {
                    decoded = codec.decode(new ByteArrayInputStream(encoded), 0);
                } catch (final EOFException e) {
                    System.out.println(e);
                }
                if (j != decoded) {
                    fail("Failed with codec: " + i + ", " + codec + " expected: " + j + ", got: " + decoded);
                }
            }
        }

        // Test encode-decode with 0
        assertEquals(0, codec.decode(new ByteArrayInputStream(codec.encode(0, 0)), 0));
    }

    @Test
    void testNormalizeAllDeltaCodecs() throws Pack200Exception {
        for (int b = 1; b <= 5; b++) {
            for (int h = 1; h <= 256; h++) {
                if (b == 1 && h != 256 || b == 5 && h == 256) {
                    continue;
                }
                for (int s = 0; s <= 2; s++) {
                    final BHSDCodec codec = new BHSDCodec(b, h, s, 1);
                    for (final long boundary : new long[] { codec.smallest(), codec.largest(), -3 * codec.cardinality(), 3 * codec.cardinality() }) {
                        for (int offset = -1; offset <= 1; offset++) {
                            final long value = boundary + offset;
                            if (value >= Integer.MIN_VALUE && value <= Integer.MAX_VALUE) {
                                assertNormalizationMatchesIteration(codec, (int) value);
                            }
                        }
                    }
                }
            }
        }
    }

    @ParameterizedTest
    @CsvSource({ "-2147483648, 0, 495", "-2147483647, 1, 496", "-1023, 1, 510", "-1022, 2, 0", "-513, 255, 509",
            "-512, 0, 510", "-511, 1, 0", "-257, 255, 254", "-256, 0, 255", "-255, 1, 256", "-1, 255, 510", "0, 0, 0", "1, 1, 1",
            "255, 255, 255", "256, 0, 256", "257, 1, 257", "510, 254, 510", "511, 255, 0", "512, 0, 1", "1022, 254, 0",
            "2147483647, 255, 15" })
    void testNormalizeBoundaries(final int value, final int expected256, final int expected511) throws Pack200Exception {
        assertEquals(expected256, new BHSDCodec(1, 256, 0, 1).normalize(value));
        assertEquals(expected511, new BHSDCodec(2, 1, 0, 1).normalize(value));
    }

    @ParameterizedTest
    @ValueSource(ints = { Integer.MIN_VALUE, -1, 0, 1, Integer.MAX_VALUE })
    void testNormalizeFullRange(final int value) throws Pack200Exception {
        assertEquals(value, new BHSDCodec(4, 256, 0, 1).normalize(value));
        assertEquals(value, Codec.DELTA5.normalize(value));
        assertEquals(value, new BHSDCodec(5, 255, 2, 1).normalize(value));
    }

    @ParameterizedTest
    @ValueSource(ints = { Integer.MIN_VALUE, -1, 0, 255, 256, Integer.MAX_VALUE })
    void testNormalizeNonDelta(final int value) throws Pack200Exception {
        assertEquals(value, Codec.BYTE1.normalize(value));
        assertEquals(value, new BHSDCodec(1, 256, 1).normalize(value));
    }

    @Test
    void testNormalizePreservesOverflowChecks() throws Exception {
        final BHSDCodec codec = new BHSDCodec(4, 204, 1, 1);
        assertEquals(2_175_528_676L, codec.cardinality());
        // Even when the mathematical sum fits, the existing checked addition rejects a cardinality larger than an int.
        assertThrows(Pack200Exception.class, () -> codec.normalize(Integer.MIN_VALUE));
        assertThrows(Pack200Exception.class, () -> codec.normalize(-1));
        assertEquals(0, codec.normalize(0));
        assertEquals(Integer.MAX_VALUE, codec.normalize(Integer.MAX_VALUE));
        assertThrows(Pack200Exception.class, () -> codec.decodeInts(1, new ByteArrayInputStream(new byte[] { 1 })));
        assertThrows(Pack200Exception.class, () -> codec.decodeInts(0, new ByteArrayInputStream(new byte[0]), Integer.MIN_VALUE));
    }

}
