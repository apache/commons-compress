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
package org.apache.commons.compress.compressors.gzip;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.SequenceInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;

import org.apache.commons.compress.compressors.CompressorException;
import org.apache.commons.compress.compressors.CompressorInputStream;
import org.apache.commons.compress.compressors.CompressorStreamFactory;
import org.apache.commons.io.IOUtils;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Tests limits on gzip member header strings without allocating large inputs or exhausting the test runner's heap.
 */
class GzipCompressorInputStreamHeaderTest {

    /**
     * The two independently limited, NUL-terminated header fields.
     */
    private enum HeaderField {
        FNAME(8),
        FCOMMENT(16);

        private final int flag;

        HeaderField(final int flag) {
            this.flag = flag;
        }

        String getValue(final GzipParameters parameters) {
            return this == FNAME ? parameters.getFileName() : parameters.getComment();
        }

        void setValue(final GzipParameters parameters, final String value) throws CompressorException {
            if (this == FNAME) {
                parameters.setFileName(value);
            } else {
                parameters.setComment(value);
            }
        }
    }

    private static final byte[] CONTENTS = "contents".getBytes(StandardCharsets.ISO_8859_1);
    private static final int DEFAULT_LIMIT = GzipCompressorInputStream.DEFAULT_MAX_HEADER_STRING_LENGTH;

    /**
     * Combines field selection with boundary lengths.
     */
    private static Stream<Arguments> boundaries(final int... lengths) {
        return Arrays.stream(HeaderField.values()).flatMap(field -> Arrays.stream(lengths).mapToObj(length -> Arguments.of(field, length)));
    }

    private static Stream<Arguments> customBoundaries() {
        return boundaries(0, 1, 2, 3);
    }

    private static Stream<Arguments> defaultBoundaries() {
        return boundaries(0, 1, DEFAULT_LIMIT - 1, DEFAULT_LIMIT);
    }

    /**
     * Joins complete gzip members.
     */
    private static byte[] join(final byte[] first, final byte[] second) throws IOException {
        final ByteArrayOutputStream output = new ByteArrayOutputStream();
        output.write(first);
        output.write(second);
        return output.toByteArray();
    }

    /**
     * Creates a member with a nonempty payload and the requested metadata.
     */
    private static byte[] member(final GzipParameters parameters) throws IOException {
        final ByteArrayOutputStream output = new ByteArrayOutputStream();
        try (GzipCompressorOutputStream stream = new GzipCompressorOutputStream(output, parameters)) {
            stream.write(CONTENTS);
        }
        return output.toByteArray();
    }

    /**
     * Creates a member containing exactly one of the optional header strings.
     */
    private static byte[] member(final HeaderField field, final String value) throws IOException {
        final GzipParameters parameters = new GzipParameters();
        field.setValue(parameters, value);
        return member(parameters);
    }

    /**
     * Creates a header string with one encoded byte per character.
     */
    private static String repeat(final int length) {
        final char[] chars = new char[length];
        Arrays.fill(chars, 'a');
        return new String(chars);
    }

    private static Stream<Arguments> truncatedBoundaries() {
        return boundaries(0, 2, 3);
    }

    /**
     * Creates an incomplete header with no terminating NUL or compressed payload.
     */
    private static byte[] unterminatedHeader(final HeaderField field, final int length) throws IOException {
        final ByteArrayOutputStream output = new ByteArrayOutputStream();
        output.write(new byte[] { 31, (byte) 139, 8, (byte) field.flag, 0, 0, 0, 0, 0, (byte) 255 });
        output.write(repeat(length).getBytes(StandardCharsets.ISO_8859_1));
        return output.toByteArray();
    }

    @Test
    void testAbsentFields() throws IOException {
        try (GzipCompressorInputStream stream = GzipCompressorInputStream.builder().setByteArray(member(new GzipParameters()))
                .setMaxHeaderStringLength(1).get()) {
            assertNull(stream.getMetaData().getFileName());
            assertNull(stream.getMetaData().getComment());
            assertArrayEquals(CONTENTS, IOUtils.toByteArray(stream));
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void testBothFieldsWithExtraFieldAndHeaderCrc(final boolean ignoreExtraField) throws IOException {
        final GzipParameters parameters = new GzipParameters();
        parameters.setFileName("abc");
        parameters.setComment("def");
        parameters.setExtraField(new ExtraField().addSubField("AB", new byte[] { 42 }));
        parameters.setHeaderCRC(true);
        try (GzipCompressorInputStream stream = GzipCompressorInputStream.builder().setByteArray(member(parameters))
                .setMaxHeaderStringLength(3).setIgnoreExtraField(ignoreExtraField).get()) {
            assertEquals("abc", stream.getMetaData().getFileName());
            assertEquals("def", stream.getMetaData().getComment());
            assertTrue(stream.getMetaData().getHeaderCRC());
            if (ignoreExtraField) {
                assertNull(stream.getMetaData().getExtraField());
            } else {
                assertEquals(parameters.getExtraField(), stream.getMetaData().getExtraField());
            }
            assertArrayEquals(CONTENTS, IOUtils.toByteArray(stream));
        }
    }

    @ParameterizedTest
    @EnumSource(HeaderField.class)
    void testBuilderChangesDoNotAffectExistingStream(final HeaderField field) throws IOException {
        final byte[] data = join(member(field, "aaa"), member(field, "aaa"));
        final GzipCompressorInputStream.Builder builder = GzipCompressorInputStream.builder().setByteArray(data)
                .setMaxHeaderStringLength(3).setDecompressConcatenated(true);
        try (GzipCompressorInputStream stream = builder.get()) {
            builder.setMaxHeaderStringLength(1);
            assertArrayEquals(join(CONTENTS, CONTENTS), IOUtils.toByteArray(stream));
        }
        assertThrows(CompressorException.class, builder::get);
    }

    @ParameterizedTest
    @EnumSource(HeaderField.class)
    void testCountsEncodedBytes(final HeaderField field) throws IOException {
        final String value = "\u00e9\u00e9";
        final GzipParameters parameters = new GzipParameters();
        parameters.setFileNameCharset(StandardCharsets.UTF_8);
        field.setValue(parameters, value);
        final byte[] data = member(parameters);
        try (GzipCompressorInputStream stream = GzipCompressorInputStream.builder().setByteArray(data)
                .setFileNameCharset(StandardCharsets.UTF_8).setMaxHeaderStringLength(4).get()) {
            assertEquals(value, field.getValue(stream.getMetaData()));
            assertArrayEquals(CONTENTS, IOUtils.toByteArray(stream));
        }
        assertThrows(CompressorException.class, () -> GzipCompressorInputStream.builder().setByteArray(data)
                .setFileNameCharset(StandardCharsets.UTF_8).setMaxHeaderStringLength(3).get());
    }

    @ParameterizedTest
    @MethodSource("customBoundaries")
    void testCustomLimitAcceptsBoundary(final HeaderField field, final int length) throws IOException {
        final String value = repeat(length);
        try (GzipCompressorInputStream stream = GzipCompressorInputStream.builder().setByteArray(member(field, value))
                .setMaxHeaderStringLength(3).get()) {
            assertEquals(value, field.getValue(stream.getMetaData()));
            assertArrayEquals(CONTENTS, IOUtils.toByteArray(stream));
        }
    }

    @ParameterizedTest
    @EnumSource(HeaderField.class)
    void testCustomLimitRejectsNextByte(final HeaderField field) throws IOException {
        final byte[] data = member(field, "aaaa");
        final CompressorException exception = assertThrows(CompressorException.class,
                () -> GzipCompressorInputStream.builder().setByteArray(data).setMaxHeaderStringLength(3).get());
        assertTrue(exception.getMessage().contains(field.name()));
    }

    @ParameterizedTest
    @MethodSource("defaultBoundaries")
    void testDefaultLimitAcceptsBoundary(final HeaderField field, final int length) throws IOException {
        final String value = repeat(length);
        try (GzipCompressorInputStream stream = GzipCompressorInputStream.builder().setByteArray(member(field, value)).get()) {
            assertEquals(value, field.getValue(stream.getMetaData()));
            assertArrayEquals(CONTENTS, IOUtils.toByteArray(stream));
        }
    }

    @ParameterizedTest
    @EnumSource(HeaderField.class)
    void testDefaultLimitAppliesToAllEntryPoints(final HeaderField field) throws IOException {
        final byte[] data = member(field, repeat(DEFAULT_LIMIT + 1));
        assertThrows(CompressorException.class, () -> GzipCompressorInputStream.builder().setByteArray(data).get());
        assertThrows(CompressorException.class, () -> new GzipCompressorInputStream(new ByteArrayInputStream(data)));
        final CompressorStreamFactory factory = new CompressorStreamFactory();
        assertThrows(CompressorException.class, () -> factory.createCompressorInputStream(new ByteArrayInputStream(data)));
        assertThrows(CompressorException.class, () -> factory.createCompressorInputStream(CompressorStreamFactory.GZIP, new ByteArrayInputStream(data)));
    }

    @ParameterizedTest
    @EnumSource(HeaderField.class)
    void testFactoryDefaultLimitAppliesToSubsequentMembers(final HeaderField field) throws IOException {
        final byte[] data = join(member(field, "abc"), member(field, repeat(DEFAULT_LIMIT + 1)));
        final CompressorStreamFactory factory = new CompressorStreamFactory(true);
        try (CompressorInputStream stream = factory.createCompressorInputStream(new ByteArrayInputStream(data))) {
            assertThrows(CompressorException.class, () -> IOUtils.toByteArray(stream));
        }
        try (CompressorInputStream stream = factory.createCompressorInputStream(CompressorStreamFactory.GZIP, new ByteArrayInputStream(data), true)) {
            assertThrows(CompressorException.class, () -> IOUtils.toByteArray(stream));
        }
    }

    @ParameterizedTest
    @ValueSource(ints = { Integer.MIN_VALUE, -1, 0 })
    void testInvalidLimitDoesNotChangeBuilder(final int limit) throws IOException {
        final GzipCompressorInputStream.Builder builder = GzipCompressorInputStream.builder()
                .setByteArray(member(HeaderField.FNAME, "aaa")).setMaxHeaderStringLength(3);
        assertThrows(IllegalArgumentException.class, () -> builder.setMaxHeaderStringLength(limit));
        try (GzipCompressorInputStream stream = builder.get()) {
            assertEquals("aaa", stream.getMetaData().getFileName());
            assertArrayEquals(CONTENTS, IOUtils.toByteArray(stream));
        }
    }

    @Test
    void testLimitsResetForEveryFieldAndMember() throws IOException {
        final GzipParameters first = new GzipParameters();
        first.setFileName("abc");
        first.setComment("def");
        final GzipParameters second = new GzipParameters();
        second.setFileName("ghi");
        second.setComment("jkl");
        final List<String> names = new ArrayList<>();
        final List<String> comments = new ArrayList<>();
        try (GzipCompressorInputStream stream = GzipCompressorInputStream.builder().setByteArray(join(member(first), member(second)))
                .setMaxHeaderStringLength(3).setDecompressConcatenated(true)
                .setOnMemberStart(in -> names.add(in.getMetaData().getFileName()))
                .setOnMemberEnd(in -> comments.add(in.getMetaData().getComment())).get()) {
            assertArrayEquals(join(CONTENTS, CONTENTS), IOUtils.toByteArray(stream));
            assertEquals("ghi", stream.getMetaData().getFileName());
            assertEquals("jkl", stream.getMetaData().getComment());
        }
        assertEquals(Arrays.asList("abc", "ghi"), names);
        assertEquals(Arrays.asList("def", "jkl"), comments);
    }

    @ParameterizedTest
    @EnumSource(HeaderField.class)
    void testNonMarkableInput(final HeaderField field) throws IOException {
        try (InputStream input = new FilterInputStream(new ByteArrayInputStream(member(field, "abc"))) {
            @Override
            public boolean markSupported() {
                return false;
            }
        }; GzipCompressorInputStream stream = GzipCompressorInputStream.builder().setInputStream(input).setMaxHeaderStringLength(3).get()) {
            assertEquals("abc", field.getValue(stream.getMetaData()));
            assertArrayEquals(CONTENTS, IOUtils.toByteArray(stream));
        }
        try (InputStream input = new FilterInputStream(new ByteArrayInputStream(unterminatedHeader(field, DEFAULT_LIMIT + 1))) {
            @Override
            public boolean markSupported() {
                return false;
            }
        }) {
            assertThrows(CompressorException.class, () -> GzipCompressorInputStream.builder().setInputStream(input).get());
        }
    }

    @ParameterizedTest
    @EnumSource(HeaderField.class)
    void testOversizedSecondMember(final HeaderField field) throws IOException {
        final byte[] data = join(member(field, "abc"), member(field, "abcd"));
        final List<String> names = new ArrayList<>();
        try (GzipCompressorInputStream stream = GzipCompressorInputStream.builder().setByteArray(data)
                .setMaxHeaderStringLength(3).setDecompressConcatenated(true)
                .setOnMemberStart(in -> names.add(field.getValue(in.getMetaData()))).get()) {
            final CompressorException exception = assertThrows(CompressorException.class, () -> IOUtils.toByteArray(stream));
            assertTrue(exception.getMessage().contains(field.name()));
        }
        assertEquals(Arrays.asList("abc"), names);
        // With concatenated decompression disabled, the second member must not be parsed.
        try (ByteArrayInputStream input = new ByteArrayInputStream(data);
                GzipCompressorInputStream stream = GzipCompressorInputStream.builder().setInputStream(input).setMaxHeaderStringLength(3).get()) {
            assertArrayEquals(CONTENTS, IOUtils.toByteArray(stream));
            assertEquals(member(field, "abcd").length, input.available());
        }
    }

    @ParameterizedTest
    @EnumSource(HeaderField.class)
    void testRaisedLimitReadsWriterOutput(final HeaderField field) throws IOException {
        final String value = repeat(2 * DEFAULT_LIMIT);
        final byte[] data = member(field, value);
        try (GzipCompressorInputStream stream = GzipCompressorInputStream.builder().setByteArray(data)
                .setMaxHeaderStringLength(value.length()).get()) {
            assertEquals(value, field.getValue(stream.getMetaData()));
            assertArrayEquals(CONTENTS, IOUtils.toByteArray(stream));
        }
    }

    @Test
    void testSetterIsFluent() {
        final GzipCompressorInputStream.Builder builder = GzipCompressorInputStream.builder();
        assertSame(builder, builder.setMaxHeaderStringLength(1));
        assertSame(builder, builder.setMaxHeaderStringLength(Integer.MAX_VALUE));
    }

    @ParameterizedTest
    @EnumSource(HeaderField.class)
    void testUnterminatedFieldAtDefaultLimit(final HeaderField field) throws IOException {
        final byte[] data = unterminatedHeader(field, DEFAULT_LIMIT);
        assertThrows(EOFException.class, () -> GzipCompressorInputStream.builder().setByteArray(data).get());
    }

    @ParameterizedTest
    @MethodSource("truncatedBoundaries")
    void testUnterminatedFieldAtOrBelowCustomLimit(final HeaderField field, final int length) throws IOException {
        final byte[] data = unterminatedHeader(field, length);
        assertThrows(EOFException.class, () -> GzipCompressorInputStream.builder().setByteArray(data).setMaxHeaderStringLength(3).get());
    }

    @ParameterizedTest
    @EnumSource(HeaderField.class)
    void testUnterminatedFieldDoesNotRequireEndOfInput(final HeaderField field) throws IOException {
        final InputStream nonTerminatingField = new InputStream() {
            private int bytesRead;

            @Override
            public int read() {
                // Permit buffered read-ahead, but fail promptly if a regression scans indefinitely.
                assertTrue(++bytesRead <= 2 * DEFAULT_LIMIT, "Header parsing did not stop at the configured limit");
                return 'a';
            }
        };
        try (InputStream input = new SequenceInputStream(new ByteArrayInputStream(unterminatedHeader(field, 0)), nonTerminatingField)) {
            final CompressorException exception = assertThrows(CompressorException.class,
                    () -> GzipCompressorInputStream.builder().setInputStream(input).get());
            assertTrue(exception.getMessage().contains(field.name()));
        }
    }

    @ParameterizedTest
    @EnumSource(HeaderField.class)
    void testUnterminatedFieldStopsBeforeRemainingInput(final HeaderField field) throws IOException {
        try (ByteArrayInputStream input = new ByteArrayInputStream(unterminatedHeader(field, DEFAULT_LIMIT + 100))) {
            final CompressorException exception = assertThrows(CompressorException.class,
                    () -> GzipCompressorInputStream.builder().setInputStream(input).get());
            assertTrue(exception.getMessage().contains(field.name()));
            // Only the first byte over the limit is needed to establish that the field is too long.
            assertEquals(99, input.available());
        }
    }
}
