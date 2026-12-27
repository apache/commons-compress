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
package org.apache.commons.compress.archivers.tar;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Tests which name an entry gets when several special records precede it.
 */
class TarSpecialRecordNameTest {

    private static final int BLOCK = 512;

    private static final byte[] CONTENT = "content".getBytes(UTF_8);

    private static byte[] archive(final byte[]... records) throws IOException {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (final byte[] record : records) {
            out.write(record);
        }
        out.write(new byte[2 * BLOCK]);
        return out.toByteArray();
    }

    static Stream<Arguments> archives() throws IOException {
        return Stream.of(
                Arguments.of("GNU long name, then pax path", "from-pax",
                        archive(gnuLongName("from-gnu"), pax(paxRecord("path", "from-pax")), file("from-header", CONTENT))),
                Arguments.of("pax path, then GNU long name", "from-gnu",
                        archive(pax(paxRecord("path", "from-pax")), gnuLongName("from-gnu"), file("from-header", CONTENT))),
                Arguments.of("GNU long name, then pax header without path", "from-header",
                        archive(gnuLongName("from-gnu"), pax(paxRecord("mtime", "1")), file("from-header", CONTENT))),
                Arguments.of("two pax headers", "second",
                        archive(pax(paxRecord("path", "first")), pax(paxRecord("path", "second")), file("from-header", CONTENT))),
                Arguments.of("two GNU long names", "second",
                        archive(gnuLongName("first"), gnuLongName("second"), file("from-header", CONTENT))),
                Arguments.of("pax path and GNU sparse name", "GNUSparseFile.0/a",
                        archive(pax(paxRecord("GNU.sparse.major", "1"), paxRecord("GNU.sparse.minor", "0"), paxRecord(TarGnuSparseKeys.NAME, "a"),
                                paxRecord(TarGnuSparseKeys.REALSIZE, "1026"), paxRecord("path", "GNUSparseFile.0/a")),
                                file("GNUSparseFile.0/a", sparseData()))));
    }

    private static byte[] file(final String name, final byte[] data) throws IOException {
        return record(name, TarConstants.LF_NORMAL, data);
    }

    private static byte[] gnuLongName(final String name) throws IOException {
        return record(TarConstants.GNU_LONGLINK, TarConstants.LF_GNUTYPE_LONGNAME, (name + '\0').getBytes(UTF_8));
    }

    private static byte[] pax(final String... records) throws IOException {
        return record("PaxHeader", TarConstants.LF_PAX_EXTENDED_HEADER_LC, String.join("", records).getBytes(UTF_8));
    }

    private static String paxRecord(final String key, final String value) {
        final String body = " " + key + "=" + value + "\n";
        int length = body.length() + 1;
        while (length != body.length() + Integer.toString(length).length()) {
            length++;
        }
        return length + body;
    }

    private static byte[] record(final String name, final byte type, final byte[] data) throws IOException {
        final TarArchiveEntry entry = new TarArchiveEntry(name, type);
        entry.setSize(data.length);
        final byte[] header = new byte[BLOCK];
        entry.writeEntryHeader(header);
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(header);
        out.write(data);
        out.write(new byte[(BLOCK - data.length % BLOCK) % BLOCK]);
        return out.toByteArray();
    }

    private static byte[] sparseData() {
        final byte[] map = "1\n1024\n2\n".getBytes(UTF_8);
        final byte[] data = Arrays.copyOf(map, BLOCK + 2);
        data[BLOCK] = 'a';
        data[BLOCK + 1] = 'b';
        return data;
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("archives")
    void testTarArchiveInputStream(final String description, final String expectedName, final byte[] archive) throws IOException {
        try (TarArchiveInputStream in = TarArchiveInputStream.builder().setByteArray(archive).get()) {
            assertEquals(expectedName, in.getNextEntry().getName());
            assertNull(in.getNextEntry());
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("archives")
    void testTarFile(final String description, final String expectedName, final byte[] archive) throws IOException {
        try (TarFile tarFile = TarFile.builder().setByteArray(archive).get()) {
            final List<TarArchiveEntry> entries = tarFile.getEntries();
            assertEquals(1, entries.size());
            assertEquals(expectedName, entries.get(0).getName());
        }
    }
}
