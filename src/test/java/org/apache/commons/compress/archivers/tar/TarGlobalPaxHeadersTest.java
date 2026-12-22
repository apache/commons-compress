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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.Test;

/**
 * Tests cumulative global PAX headers for both TAR readers.
 */
class TarGlobalPaxHeadersTest {

    private static final int RECORD_SIZE = TarConstants.DEFAULT_RCDSIZE;
    private static final String FIRST_KEY = "vendor.first";
    private static final String SECOND_KEY = "vendor.second";

    private static void appendEntry(final ByteArrayOutputStream bytes, final String name, final byte type, final byte[] data) throws IOException {
        final TarArchiveEntry entry = new TarArchiveEntry(name, type);
        entry.setSize(data.length);
        final byte[] header = new byte[RECORD_SIZE];
        entry.writeEntryHeader(header);
        bytes.write(header);
        bytes.write(data);
        bytes.write(new byte[(RECORD_SIZE - data.length % RECORD_SIZE) % RECORD_SIZE]);
    }

    private static byte[] archive(final boolean deleteFirst) throws IOException {
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        final String first = paxRecord(FIRST_KEY, "alpha") + paxRecord("uname", "alice");
        final String second = paxRecord(SECOND_KEY, "beta") + paxRecord("gname", "staff") + (deleteFirst ? paxRecord(FIRST_KEY, "") : "");
        appendEntry(bytes, "GlobalHeader1", TarConstants.LF_PAX_GLOBAL_EXTENDED_HEADER, first.getBytes(StandardCharsets.US_ASCII));
        appendEntry(bytes, "GlobalHeader2", TarConstants.LF_PAX_GLOBAL_EXTENDED_HEADER, second.getBytes(StandardCharsets.US_ASCII));
        appendEntry(bytes, "file.txt", TarConstants.LF_NORMAL, new byte[0]);
        bytes.write(new byte[2 * RECORD_SIZE]);
        return bytes.toByteArray();
    }

    private static String paxRecord(final String key, final String value) {
        final String body = " " + key + "=" + value + "\n";
        int length = body.length() + 1;
        while (length != body.length() + Integer.toString(length).length()) {
            length = body.length() + Integer.toString(length).length();
        }
        return length + body;
    }

    @Test
    void testEmptyGlobalPaxValueRemovesEarlierValueForFile() throws IOException {
        try (TarFile file = TarFile.builder().setByteArray(archive(true)).get()) {
            final TarArchiveEntry entry = file.getEntries().get(0);
            assertNull(entry.getExtraPaxHeader(FIRST_KEY));
            assertEquals("beta", entry.getExtraPaxHeader(SECOND_KEY));
            assertEquals("alice", entry.getUserName());
            assertEquals("staff", entry.getGroupName());
        }
    }

    @Test
    void testEmptyGlobalPaxValueRemovesEarlierValueForStream() throws IOException {
        try (TarArchiveInputStream stream = TarArchiveInputStream.builder().setByteArray(archive(true)).get()) {
            final TarArchiveEntry entry = stream.getNextEntry();
            assertNull(entry.getExtraPaxHeader(FIRST_KEY));
            assertEquals("beta", entry.getExtraPaxHeader(SECOND_KEY));
            assertEquals("alice", entry.getUserName());
            assertEquals("staff", entry.getGroupName());
        }
    }

    @Test
    void testGlobalPaxValuesAccumulateForFile() throws IOException {
        try (TarFile file = TarFile.builder().setByteArray(archive(false)).get()) {
            final TarArchiveEntry entry = file.getEntries().get(0);
            assertEquals("alpha", entry.getExtraPaxHeader(FIRST_KEY));
            assertEquals("beta", entry.getExtraPaxHeader(SECOND_KEY));
            assertEquals("alice", entry.getUserName());
            assertEquals("staff", entry.getGroupName());
        }
    }

    @Test
    void testGlobalPaxValuesAccumulateForStream() throws IOException {
        try (TarArchiveInputStream stream = TarArchiveInputStream.builder().setByteArray(archive(false)).get()) {
            final TarArchiveEntry entry = stream.getNextEntry();
            assertEquals("alpha", entry.getExtraPaxHeader(FIRST_KEY));
            assertEquals("beta", entry.getExtraPaxHeader(SECOND_KEY));
            assertEquals("alice", entry.getUserName());
            assertEquals("staff", entry.getGroupName());
        }
    }
}
