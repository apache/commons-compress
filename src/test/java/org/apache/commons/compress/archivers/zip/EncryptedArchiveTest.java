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

package org.apache.commons.compress.archivers.zip;

import static org.apache.commons.compress.AbstractTest.getURI;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;

import org.apache.commons.io.IOUtils;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class EncryptedArchiveTest {

    private static byte[] readRaw(final ZipFile zipFile, final ZipArchiveEntry entry) throws IOException {
        try (InputStream inputStream = zipFile.getRawInputStream(entry)) {
            return IOUtils.toByteArray(inputStream);
        }
    }

    @TempDir
    private Path tempDir;

    /**
     * Tests that the copy of an encrypted entry is still marked as encrypted, both in the local file header and in the central directory.
     */
    @ParameterizedTest
    // @formatter:off
    @CsvSource({
        "password-encrypted.zip,   true,  false",
        "password-encrypted.zip,   false, false",
        "password-encrypted.zip,   true,  true",
        "password-encrypted.zip,   false, true",
        "zip-stored-encrypted.zip, true,  false",
        "zip-stored-encrypted.zip, false, false"
    })
    // @formatter:on
    void testCopyRawEntries(final String name, final boolean seekable, final boolean dataDescriptor) throws IOException {
        final File copy = tempDir.resolve("copy.zip").toFile();
        try (ZipFile source = ZipFile.builder().setURI(getURI(name)).get()) {
            final List<ZipArchiveEntry> entries = Collections.list(source.getEntries());
            // The password of an encrypted entry with a data descriptor is verified against the time instead of the CRC.
            entries.stream().map(ZipArchiveEntry::getGeneralPurposeBit).filter(GeneralPurposeBit::usesEncryption)
                    .forEach(b -> b.useDataDescriptor(dataDescriptor));
            try (ZipArchiveOutputStream out = seekable ? new ZipArchiveOutputStream(copy) : new ZipArchiveOutputStream(Files.newOutputStream(copy.toPath()))) {
                source.copyRawEntries(out, entry -> true);
            }
            try (ZipFile target = ZipFile.builder().setFile(copy).get();
                    ZipArchiveInputStream stream = ZipArchiveInputStream.builder().setFile(copy).get()) {
                assertEquals(entries.size(), Collections.list(target.getEntries()).size());
                for (final ZipArchiveEntry expected : entries) {
                    final boolean encrypted = expected.getGeneralPurposeBit().usesEncryption();
                    final ZipArchiveEntry entry = target.getEntry(expected.getName());
                    assertEquals(encrypted, entry.getGeneralPurposeBit().usesEncryption(), expected.getName());
                    assertEquals(encrypted && dataDescriptor, entry.getGeneralPurposeBit().usesDataDescriptor(), expected.getName());
                    assertEquals(expected.getTime(), entry.getTime(), expected.getName());
                    assertEquals(expected.getCrc(), entry.getCrc(), expected.getName());
                    assertArrayEquals(readRaw(source, expected), readRaw(target, entry), expected.getName());
                }
                final ZipArchiveEntry first = stream.getNextZipEntry();
                assertTrue(first.getGeneralPurposeBit().usesEncryption());
                assertEquals(dataDescriptor, first.getGeneralPurposeBit().usesDataDescriptor());
            }
        }
    }

    @Test
    void testReadPasswordEncryptedEntryViaStream() throws IOException {
        try (ZipArchiveInputStream zin = ZipArchiveInputStream.builder().setURI(getURI("password-encrypted.zip")).get()) {
            final ZipArchiveEntry zae = zin.getNextZipEntry();
            assertEquals("LICENSE.txt", zae.getName());
            assertTrue(zae.getGeneralPurposeBit().usesEncryption());
            assertFalse(zae.getGeneralPurposeBit().usesStrongEncryption());
            assertFalse(zin.canReadEntryData(zae));
            final UnsupportedZipFeatureException ex = assertThrows(UnsupportedZipFeatureException.class, () -> {
                final byte[] buf = new byte[1024];
                zin.read(buf, 0, buf.length);
            }, "expected an exception");
            assertSame(UnsupportedZipFeatureException.Feature.ENCRYPTION, ex.getFeature());
            assertTrue(ex.getFeature().toString().contains("encryption"));
        }
    }

    @Test
    void testReadPasswordEncryptedEntryViaZipFile() throws IOException {
        try (ZipFile zf = ZipFile.builder().setURI(getURI("password-encrypted.zip")).get()) {
            final ZipArchiveEntry zae = zf.getEntry("LICENSE.txt");
            assertTrue(zae.getGeneralPurposeBit().usesEncryption());
            assertFalse(zae.getGeneralPurposeBit().usesStrongEncryption());
            assertFalse(zf.canReadEntryData(zae));
            final UnsupportedZipFeatureException ex = assertThrows(UnsupportedZipFeatureException.class, () -> zf.getInputStream(zae), "expected an exception");
            assertSame(UnsupportedZipFeatureException.Feature.ENCRYPTION, ex.getFeature());
            assertTrue(ex.getFeature().toString().contains("encryption"));
        }
    }
}
