/*
 * Licensed to the Apache Software Foundation (ASF) under one or more contributor license
 * agreements. See the NOTICE file distributed with this work for additional information regarding
 * copyright ownership. The ASF licenses this file to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance with the License. You may obtain a
 * copy of the License at https://www.apache.org/licenses/LICENSE-2.0 Unless required by applicable
 * law or agreed to in writing, software distributed under the License is distributed on an "AS IS"
 * BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. See the License
 * for the specific language governing permissions and limitations under the License.
 */
package org.apache.commons.compress.archivers.zip;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;

import org.apache.commons.lang3.concurrent.LazyInitializer;
import org.apache.commons.lang3.function.FailableSupplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Regression test for java.util.zip.ZipFile compatibility with ZIP64 archives that remain small on
 * disk but contain very large uncompressed entries.
 */
class ZipJavaUtilZip64CompatibilityTest {

    private static final String BIG_TXT = "big.txt";

    private static final int CHUNK_SIZE = 1024 * 1024;

    private static final long HUGE_UNCOMPRESSED_SIZE = (1L << 32) + 1L;

    private static final Pattern PATTERN_JAVA_RUNTIME_VERSION = Pattern.compile("^([0-9]+[.][0-9]+)[.]([0-9]+)[^0-9]([^-+_]+).*");

    @TempDir
    private static File staticTempDirFile;

    private static final LazyInitializer<File> HUGE_ENTRY_ARCHIVE_APACHE =
        newFileInitializer(ZipJavaUtilZip64CompatibilityTest::writeHugeEntryArchiveApache);

    private static final LazyInitializer<File> HUGE_ENTRY_ARCHIVE_JUZ =
        newFileInitializer(ZipJavaUtilZip64CompatibilityTest::writeHugeEntryArchiveJUZ);

    @Test
    // @org.junit.jupiter.api.condition.EnabledIf("isOldJuzUnzip")
    void testApacheHugeEntryCompatibleWithJuzUnzip() throws Exception {
        // This test was failing with rel/commons-compress-1.28.0-1045-ga70796b73
        // java.util.zip.ZipException: invalid CEN header (bad signature)
        // at java.util.zip.ZipFile.open(Native Method)
        final File archive = HUGE_ENTRY_ARCHIVE_APACHE.get();
        validateZipFileJUZ(archive);
    }

    @Test
    void testApacheHugeEntryCompatibleWithOldJavaUnzip() throws Exception {
        // This test was failing with rel/commons-compress-1.28.0-1045-ga70796b73
        // java.util.zip.ZipException: invalid CEN header (bad signature)
        // at
        // org.apache.commons.compress.archivers.zip.ZipJavaUtilZip64CompatibilityTest.validateWithFakeOldJavaUnzip
        final File archive = HUGE_ENTRY_ARCHIVE_APACHE.get();
        validateWithFakeOldJavaUnzip(archive);
    }

    @Test
    // @org.junit.jupiter.api.condition.EnabledIf("isOldJuzUnzip")
    void testJavaZipHugeEntryCompatibleWithJuzUnzip() throws Exception {
        final File archive = HUGE_ENTRY_ARCHIVE_JUZ.get();
        validateZipFileJUZ(archive);
    }

    @Test
    void testJavaZipHugeEntryCompatibleWithOldJavaUnzip() throws Exception {
        final File archive = HUGE_ENTRY_ARCHIVE_JUZ.get();
        validateWithFakeOldJavaUnzip(archive);
    }

    private static File writeHugeEntryArchiveApache() throws IOException {
        File out = createStaticTempFile();
        try (
            BufferedOutputStream bos = openBos(out);
            ZipArchiveOutputStream zaos = new ZipArchiveOutputStream(bos)) {
            zaos.setUseZip64(Zip64Mode.AsNeeded);

            final ZipArchiveEntry entry = new ZipArchiveEntry(BIG_TXT);
            setupHugeEntry(entry);
            zaos.putArchiveEntry(entry);

            writeHugeEntry(zaos);

            zaos.closeArchiveEntry();
            zaos.finish();
        }
        assertTrue(out.length() < 10_000_000L, "expected a small compressed archive");
        return out;
    }

    private static File writeHugeEntryArchiveJUZ() throws IOException {
        File out = createStaticTempFile();
        try (
            BufferedOutputStream bos = openBos(out);
            java.util.zip.ZipOutputStream zaos = new java.util.zip.ZipOutputStream(bos)) {

            ZipEntry entry = new ZipEntry(BIG_TXT);
            setupHugeEntry(entry);
            zaos.putNextEntry(entry);

            writeHugeEntry(zaos);

            zaos.closeEntry();
            zaos.finish();
        }
        assertTrue(out.length() < 10_000_000L, "expected a small compressed archive");
        return out;
    }

    private static void setupHugeEntry(ZipEntry entry) {
        entry.setMethod(ZipEntry.DEFLATED);
        entry.setSize(HUGE_UNCOMPRESSED_SIZE);
    }

    private static void writeHugeEntry(OutputStream zaos) throws IOException {
        final byte[] chunk = new byte[CHUNK_SIZE];
        long toWrite = HUGE_UNCOMPRESSED_SIZE;
        while (toWrite > 0) {
            final int n = (int) Math.min(chunk.length, toWrite);
            zaos.write(chunk, 0, n);
            toWrite -= n;
        }
    }

    /**
     * <p>
     * Mimic <a href=
     * "https://raw.githubusercontent.com/openjdk/jdk8u/jdk8u181-b13/jdk/src/share/native/java/util/zip/zip_util.c">https://raw.githubusercontent.com/openjdk/jdk8u/jdk8u181-b13/jdk/src/share/native/java/util/zip/zip_util.c</a>
     * </p>
     */
    static void validateWithFakeOldJavaUnzip(final File archive) throws IOException {
        if ("".length() == 10) {
            if (isOldJuzUnzip0()) {
                validateZipFileJUZ(archive);
                return;
            }
        }
        try (
            ZipFile ignored = ZipFile.builder().setFile(archive).get();
            RandomAccessFile file = new RandomAccessFile(archive, "r")) {
            final int tailLength = (int) Math.min(file.length(), 22L + 0xffff);
            final byte[] tail = new byte[tailLength];
            file.seek(file.length() - tailLength);
            file.readFully(tail);
            for (int position = tail.length - 22; position >= 0; position--) {
                if (ZipLong.getValue(tail, position) == 0x06054b50L && position + 22 + ZipShort
                    .getValue(tail, position + 20) == tail.length) {
                    final long directorySize = ZipLong.getValue(tail, position + 12);
                    final long directoryOffset = ZipLong.getValue(tail, position + 16);
                    final int entries = ZipShort.getValue(tail, position + 10);
                    if (directorySize != 0xffffffffL && directoryOffset != 0xffffffffL
                        && entries != 0xffff && directorySize > 0) {
                        final long directoryStart =
                            file.length() - tailLength + position - directorySize;
                        if (directoryStart < 0 || directoryStart + 4 > file.length()) {
                            throw new ZipException("invalid central directory position");
                        }
                        file.seek(directoryStart);
                        final byte[] signature = new byte[4];
                        file.readFully(signature);
                        if (ZipLong.getValue(signature) != ZipLong.CFH_SIG.getValue()) {
                            throw new ZipException("invalid CEN header (bad signature)");
                        }
                    }
                    return;
                }
            }
            throw new ZipException("end of central directory not found");
        }
    }

    static void validateZipFileJUZ(final File archive) throws IOException {
        try (java.util.zip.ZipFile ignored = new java.util.zip.ZipFile(archive)) {
            // no-op
        }
    }

    /** used in @EnabledIf */
    boolean isOldJuzUnzip() {
        return Boolean.TRUE.equals(isOldJuzUnzip0());
    }

    /**
     * <p>
     * OpenJDK 8u181 only consults ZIP64 end records when an ordinary end-record field has a
     * sentinel value; newer Java 8 updates changed that behavior.
     * </p>
     * 
     * @return TRUE if java.util.zip supports unzipping zip64 but is too strict; FALSE if it's
     *         tolerant; null if unknown
     */
    static Boolean isOldJuzUnzip0() {
        final String version = System.getProperty("java.runtime.version");
        Matcher m = PATTERN_JAVA_RUNTIME_VERSION.matcher(version);
        final boolean found = m.find();
        assertTrue(found, PATTERN_JAVA_RUNTIME_VERSION + " is not matched by: " + version);
        String g1 = m.group(1);
        String g3 = m.group(3);
        if (g1.equals("1.8")) {
            int update = Integer.parseInt(g3);
            // openjdk-1.8.0.181 throws
            // openjdk-1.8.0.514 does not throw
            if (update <= 181) {
                return true;
            }
            if (update >= 514) {
                return false;
            }
        }
        return null;
    }

    private static BufferedOutputStream openBos(final File out) throws IOException {
        final FileOutputStream fos = new FileOutputStream(out);
        BufferedOutputStream bos = null;
        try {
            bos = new BufferedOutputStream(fos);
        } finally {
            if (bos == null) {
                fos.close();
            }
        }
        return bos;
    }

    private static File createStaticTempFile() throws IOException {
        return File.createTempFile("testfile", "", getStaticTempDirFile());
    }

    private static File getStaticTempDirFile() {
        return staticTempDirFile;
    }

    /**
     * Allows sharing class-wide files among multiple tests because generating same zip with huge
     * entries takes too much time.
     */
    private static LazyInitializer<File> newFileInitializer(
            FailableSupplier<File, ? extends Exception> initializer) {
        return LazyInitializer
            .<File>builder()
            .setInitializer((FailableSupplier<File, ? extends Exception>) initializer)
            .get();
    }
}
