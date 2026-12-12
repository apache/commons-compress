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
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.util.Arrays;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Tests the structural restrictions in Pack200 section 6.7.1 and unbounded, valid B codec chains.
 */
@Timeout(10)
class CodecEncodingNestingTest {

    static Stream<Arguments> invalidPopulationNesting() {
        // Explicit F, T, U, and implicit-token F and U positions, respectively.
        final byte[][] prefixes = { { (byte) 141 }, { (byte) 142 }, { (byte) 142, 1 }, { (byte) 145 }, { (byte) 146 } };
        return Arrays.stream(prefixes).flatMap(prefix -> Stream.of(
                Arguments.of(concat(prefix, new byte[] { (byte) 141 })),
                Arguments.of(concat(prefix, new byte[] { 117, (byte) 141 })),
                Arguments.of(concat(prefix, runChain(200, 141)))));
    }

    static IntStream populationSpecifiers() {
        return IntStream.rangeClosed(141, 188);
    }

    static IntStream runSpecifiers() {
        return IntStream.rangeClosed(117, 140);
    }

    static Stream<byte[]> truncatedSpecifiers() {
        final Stream<byte[]> complete = Stream.concat(Stream.of(new byte[] { 116, 0, (byte) 255 }),
                Stream.concat(runSpecifiers().mapToObj(CodecEncodingNestingTest::simpleRun),
                        populationSpecifiers().mapToObj(CodecEncodingNestingTest::simplePopulation)));
        return complete.flatMap(bytes -> IntStream.range(1, bytes.length).mapToObj(length -> Arrays.copyOf(bytes, length)));
    }

    private static byte[] concat(final byte[]... arrays) {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (final byte[] bytes : arrays) {
            out.write(bytes, 0, bytes.length);
        }
        return out.toByteArray();
    }

    private static Codec parse(final byte[] specifier, final Codec defaultCodec) throws IOException {
        final ByteArrayInputStream in = new ByteArrayInputStream(specifier);
        final Codec codec = CodecEncoding.getCodec(in.read(), in, defaultCodec);
        assertEquals(0, in.available());
        return codec;
    }

    private static byte[] runChain(final int count, final int terminal) {
        final byte[] bytes = new byte[count + 1];
        Arrays.fill(bytes, (byte) 125); // K=4, A=default, explicit B.
        bytes[count] = (byte) terminal;
        return bytes;
    }

    private static byte[] simplePopulation(final int value) {
        final int offset = value - 141;
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(value);
        if ((offset & 1) == 0) {
            out.write(1);
        }
        if (offset >> 2 == 0) {
            out.write(3);
        }
        if ((offset & 2) == 0) {
            out.write(2);
        }
        return out.toByteArray();
    }

    private static byte[] simpleRun(final int value) {
        final int offset = value - 117;
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(value);
        if ((offset & 4) != 0) {
            out.write(255);
        }
        if ((offset & 8) == 0) {
            out.write(1);
        }
        if ((offset & 16) == 0) {
            out.write(2);
        }
        return out.toByteArray();
    }

    @ParameterizedTest
    @MethodSource("populationSpecifiers")
    void testAllPopulationSpecifiers(final int value) throws IOException {
        final PopulationCodec codec = assertInstanceOf(PopulationCodec.class, parse(simplePopulation(value), Codec.UNSIGNED5));
        final int offset = value - 141;
        assertSame((offset & 1) == 0 ? CodecEncoding.getCanonicalCodec(1) : Codec.UNSIGNED5, codec.getFavouredCodec());
        assertSame((offset & 2) == 0 ? CodecEncoding.getCanonicalCodec(2) : Codec.UNSIGNED5, codec.getUnfavouredCodec());
        if (offset >> 2 == 0) {
            assertSame(CodecEncoding.getCanonicalCodec(3), codec.getTokenCodec());
        } else {
            assertNull(codec.getTokenCodec());
        }
    }

    @ParameterizedTest
    @MethodSource("runSpecifiers")
    void testAllRunSpecifiers(final int value) throws IOException {
        final RunCodec codec = assertInstanceOf(RunCodec.class, parse(simpleRun(value), Codec.UNSIGNED5));
        final int offset = value - 117;
        assertEquals(((offset & 4) == 0 ? 4 : 256) * new int[] { 1, 16, 256, 4096 }[offset & 3], codec.getK());
        assertSame((offset & 8) == 0 ? CodecEncoding.getCanonicalCodec(1) : Codec.UNSIGNED5, codec.getACodec());
        assertSame((offset & 16) == 0 ? CodecEncoding.getCanonicalCodec(2) : Codec.UNSIGNED5, codec.getBCodec());
    }

    @Test
    void testHeaderStreamReusedWithoutReadAhead() throws IOException {
        final ByteArrayInputStream in = new ByteArrayInputStream(new byte[] { 1, 2, 116, 0, (byte) 255, 99 });
        assertInstanceOf(RunCodec.class, CodecEncoding.getCodec(117, in, Codec.UNSIGNED5));
        assertEquals(new BHSDCodec(1, 256), CodecEncoding.getCodec(in.read(), in, Codec.UNSIGNED5));
        assertEquals(99, in.read());
    }

    @ParameterizedTest
    @ValueSource(ints = { 189, 255, 256 })
    void testInvalidEncoding(final int value) {
        assertThrows(Pack200Exception.class, () -> CodecEncoding.getCodec(value, null, Codec.BYTE1));
    }

    @ParameterizedTest
    @MethodSource("invalidPopulationNesting")
    void testInvalidPopulationNesting(final byte[] specifier) {
        final Pack200Exception exception = assertThrows(Pack200Exception.class, () -> parse(specifier, Codec.BYTE1));
        assertEquals("Population codecs cannot be nested, even indirectly", exception.getMessage());
    }

    @ParameterizedTest
    @ValueSource(ints = { 117, 125, 133, 140 })
    void testInvalidRunACodec(final int nested) {
        final byte[] headers = new byte[65536];
        Arrays.fill(headers, (byte) nested);
        final Pack200Exception exception = assertThrows(Pack200Exception.class,
                () -> CodecEncoding.getCodec(117, new ByteArrayInputStream(headers), Codec.BYTE1));
        assertEquals("A Run codec cannot directly contain another Run codec as its A codec", exception.getMessage());
    }

    @Test
    void testNegativeEncodingRetainsArgumentCheck() {
        assertThrows(IllegalArgumentException.class, () -> CodecEncoding.getCodec(-1, null, Codec.BYTE1));
    }

    @ParameterizedTest
    @ValueSource(ints = { 64, 65, 200, 65536 })
    void testLongRunChainBulk(final int count) throws IOException {
        final Codec codec = parse(runChain(count, 1), Codec.DELTA5);
        final byte[] encoded = new byte[4 * count + 1];
        Arrays.fill(encoded, (byte) 2); // DELTA5 differences of +1, reset at each run.
        encoded[encoded.length - 1] = 99;
        final int[] expected = IntStream.range(0, encoded.length).map(i -> i % 4 + 1).toArray();
        expected[expected.length - 1] = 99;
        final ByteArrayInputStream in = new ByteArrayInputStream(encoded);
        assertArrayEquals(expected, codec.decodeInts(expected.length, in));
        assertEquals(0, in.available());
        Codec current = codec;
        for (int i = 0; i < count; i++) {
            final RunCodec run = assertInstanceOf(RunCodec.class, current);
            assertEquals(encoded.length - 4 * i, run.lastBandLength);
            current = run.getBCodec();
        }
    }

    @Test
    void testLongRunChainScalar() throws IOException {
        final int count = 65536;
        final Codec codec = parse(runChain(count, 3), Codec.DELTA5);
        final byte[] encoded = new byte[4 * count + 3];
        Arrays.fill(encoded, (byte) 2);
        // BYTE1 delta tail must start at zero, then normalize at its cardinality.
        Arrays.fill(encoded, 4 * count, encoded.length, (byte) 128);
        final ByteArrayInputStream in = new ByteArrayInputStream(encoded);
        for (int i = 0; i < 4 * count; i++) {
            assertEquals(i % 4 + 1, codec.decode(in));
        }
        assertEquals(128, codec.decode(in));
        assertEquals(0, codec.decode(in));
        assertEquals(128, codec.decode(in));
        assertEquals(0, in.available());
    }

    @ParameterizedTest
    @ValueSource(ints = { 0, 1, 2 })
    void testLongRunChainsInsidePopulation(final int position) throws IOException {
        final int count = 16384;
        final int n = 4 * count + 1;
        final int unsigned = CodecEncoding.getSpecifierForDefaultCodec(Codec.UNSIGNED5);
        final byte[] chain = runChain(count, unsigned);
        final byte[] basic = { (byte) unsigned };
        final byte[] specifier = concat(new byte[] { (byte) 141 }, position == 0 ? chain : basic, position == 1 ? chain : basic,
                position == 2 ? chain : new byte[] { 0 });
        final Codec codec = parse(specifier, Codec.UNSIGNED5);
        final int[] expected;
        final byte[] encoded;
        if (position == 0) {
            expected = IntStream.rangeClosed(1, n).toArray();
            encoded = concat(Codec.UNSIGNED5.encode(expected), Codec.UNSIGNED5.encode(n), Codec.UNSIGNED5.encode(expected));
        } else {
            expected = new int[n + 1];
            Arrays.fill(expected, 9);
            expected[0] = 7;
            final int[] tokens = new int[expected.length];
            tokens[0] = 1;
            final int[] unfavored = new int[n];
            Arrays.fill(unfavored, 9);
            encoded = concat(new byte[] { 7, 7 }, Codec.UNSIGNED5.encode(tokens), Codec.UNSIGNED5.encode(unfavored));
        }
        final ByteArrayInputStream in = new ByteArrayInputStream(encoded);
        assertArrayEquals(expected, codec.decodeInts(expected.length, in));
        assertEquals(0, in.available());
    }

    @Test
    void testLongRunChainWithPopulationSiblings() throws IOException {
        final int count = 1024;
        final ByteArrayOutputStream headers = new ByteArrayOutputStream();
        final ByteArrayOutputStream data = new ByteArrayOutputStream();
        for (int i = 0; i < count; i++) {
            headers.write(117);
            headers.write(148); // A Population codec with default F and U and an implicit token codec.
        }
        headers.write(148);
        for (int i = 0; i <= count; i++) {
            data.write(new byte[] { 7, 7, 1, 0, 1, 0, 8, 9 });
        }
        final int[] values = { 7, 8, 7, 9 };
        final int[] expected = IntStream.range(0, 4 * (count + 1)).map(i -> values[i % 4]).toArray();
        final Codec codec = parse(headers.toByteArray(), Codec.BYTE1);
        final ByteArrayInputStream in = new ByteArrayInputStream(data.toByteArray());
        assertArrayEquals(expected, codec.decodeInts(expected.length, in));
        assertEquals(0, in.available());
    }

    @Test
    void testTruncatedLongRunChain() {
        final byte[] specifier = new byte[65536];
        Arrays.fill(specifier, (byte) 125);
        assertThrows(EOFException.class, () -> parse(specifier, Codec.BYTE1));
    }

    @Test
    void testPopulationInRunACodecCanContainRun() throws IOException {
        final byte[] specifier = concat(new byte[] { 117, (byte) 144 }, runChain(200, 1), new byte[] { 1 });
        final RunCodec codec = assertInstanceOf(RunCodec.class, parse(specifier, Codec.BYTE1));
        final PopulationCodec population = assertInstanceOf(PopulationCodec.class, codec.getACodec());
        assertInstanceOf(RunCodec.class, population.getTokenCodec());
    }

    @Test
    void testPopulationSiblingsAreAllowed() throws IOException {
        final RunCodec codec = assertInstanceOf(RunCodec.class, parse(new byte[] { 117, (byte) 148, (byte) 148 }, Codec.BYTE1));
        assertInstanceOf(PopulationCodec.class, codec.getACodec());
        assertInstanceOf(PopulationCodec.class, codec.getBCodec());
    }

    @ParameterizedTest
    @MethodSource("truncatedSpecifiers")
    void testTruncatedSpecifier(final byte[] specifier) {
        assertThrows(EOFException.class, () -> parse(specifier, Codec.UNSIGNED5));
    }
}
