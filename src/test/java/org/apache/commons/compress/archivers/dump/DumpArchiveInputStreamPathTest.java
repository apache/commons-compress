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
package org.apache.commons.compress.archivers.dump;

import static org.apache.commons.compress.archivers.dump.DumpArchiveConstants.TP_SIZE;
import static org.apache.commons.compress.archivers.dump.DumpArchiveTestFactory.createSegment;
import static org.apache.commons.compress.archivers.dump.DumpArchiveTestFactory.createSummary;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.lang.management.ThreadMXBean;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;

import org.apache.commons.compress.utils.ByteUtils;
import org.apache.commons.io.IOUtils;
import org.apache.commons.lang3.SystemUtils;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Tests incremental path resolution, including bounded resource use on deep and incomplete directory trees.
 */
class DumpArchiveInputStreamPathTest {

    /**
     * Runs resource regressions in a separate JVM so a failure cannot exhaust the test runner's heap or leave a parsing thread running.
     */
    public static class PathProbe {

        /**
         * Reads a generated archive using a bounded heap.
         *
         * @param args the archive path and the scenario name.
         * @throws IOException on an archive error.
         */
        public static void main(final String[] args) throws IOException {
            final long allocatedBefore = allocatedBytes();
            try (DumpArchiveInputStream in = DumpArchiveInputStream.builder().setPath(Paths.get(args[0])).get()) {
                if ("deep".equals(args[1])) {
                    for (int depth = 0; depth < 10000; depth++) {
                        final DumpArchiveEntry entry = in.getNextEntry();
                        assertNotNull(entry);
                        assertEquals(depth + 2, entry.getIno());
                        assertEquals(depth * 2, entry.getName().length());
                    }
                } else if ("unresolved".equals(args[1])) {
                    assertEquals("", in.getNextEntry().getName());
                } else if ("reparent".equals(args[1]) || "toggle".equals(args[1])) {
                    assertEquals("", in.getNextEntry().getName());
                    assertEquals("branch/", in.getNextEntry().getName());
                    final boolean toggle = "toggle".equals(args[1]);
                    for (int i = 0; i < (toggle ? 500 : 1000); i++) {
                        assertEquals(toggle || i % 2 == 0 ? "a/" : "b/", in.getNextEntry().getName());
                    }
                }
                assertNull(in.getNextEntry());
            }
            final long allocatedAfter = allocatedBytes();
            if (!"deep".equals(args[1]) && allocatedBefore >= 0 && allocatedAfter >= allocatedBefore) {
                // Repeated waiter copies or needless subtree invalidation allocate over 1 GiB. Allow ample room for linear parser allocations.
                final long allocated = allocatedAfter - allocatedBefore;
                assertTrue(allocated < 512L * 1024 * 1024, () -> "Excessive allocation while resolving paths: " + allocated);
            }
        }
    }

    /**
     * Gets allocation accounting for the isolated probe's main thread, or -1 on JVMs that do not expose it.
     */
    private static long allocatedBytes() {
        try {
            final Class<?> allocationBean = Class.forName("com.sun.management.ThreadMXBean");
            final ThreadMXBean bean = ManagementFactory.getThreadMXBean();
            if (allocationBean.isInstance(bean)) {
                for (final ThreadInfo thread : bean.getThreadInfo(bean.getAllThreadIds())) {
                    if (thread != null && thread.getThreadName().equals(Thread.currentThread().getName())) {
                        return (Long) allocationBean.getMethod("getThreadAllocatedBytes", long.class).invoke(bean, thread.getThreadId());
                    }
                }
            }
        } catch (final ReflectiveOperationException | SecurityException ignored) {
            // Allocation accounting is optional; the heap and timeout limits still apply on other JVMs.
        }
        return -1;
    }

    /**
     * Creates a directory record; its parent is supplied by the enclosing inode segment.
     */
    private static Dirent child(final int ino, final String name) {
        return new Dirent(ino, 0, 4, name);
    }

    /**
     * Writes a checksummed inode header with non-sparse data records.
     */
    private static void inode(final OutputStream out, final int ino, final boolean directory, final long size, final int count) throws IOException {
        final byte[] header = createSegment(DumpArchiveConstants.SEGMENT_TYPE.INODE);
        ByteUtils.toLittleEndian(header, ino, 20, 4);
        ByteUtils.toLittleEndian(header, directory ? 0x4000 : 0x8000, 32, 2);
        ByteUtils.toLittleEndian(header, size, 40, 8);
        ByteUtils.toLittleEndian(header, count, 160, 4);
        for (int i = 0; i < count; i++) {
            header[164 + i] = 1;
        }
        ByteUtils.toLittleEndian(header, DumpArchiveUtil.calculateChecksum(header), 28, 4);
        out.write(header);
    }

    /**
     * Collects entry names without retaining the entries themselves.
     */
    private static List<String> names(final byte[] archive) throws IOException {
        final List<String> result = new ArrayList<>();
        try (DumpArchiveInputStream in = DumpArchiveInputStream.builder().setByteArray(archive).get()) {
            DumpArchiveEntry entry;
            while ((entry = in.getNextEntry()) != null) {
                result.add(entry.getName());
            }
            assertNull(in.getNextEntry());
        }
        return result;
    }

    /**
     * Writes a directory, padding the final dirent of each block to its boundary.
     */
    private static void writeDirectory(final OutputStream out, final int ino, final Dirent... entries) throws IOException {
        final List<byte[]> blocks = new ArrayList<>();
        byte[] block = new byte[TP_SIZE];
        int offset = 0;
        int lastOffset = 0;
        // Include a dot entry so empty directories also have a valid data block.
        final List<Dirent> records = new ArrayList<>();
        records.add(child(ino, "."));
        records.addAll(Arrays.asList(entries));
        for (final Dirent record : records) {
            final byte[] name = record.getName().getBytes(StandardCharsets.UTF_8);
            final int length = (8 + name.length + 1 + 3) / 4 * 4;
            if (offset + length > TP_SIZE) {
                ByteUtils.toLittleEndian(block, TP_SIZE - lastOffset, lastOffset + 4, 2);
                blocks.add(block);
                block = new byte[TP_SIZE];
                offset = 0;
            }
            ByteUtils.toLittleEndian(block, record.getIno(), offset, 4);
            ByteUtils.toLittleEndian(block, length, offset + 4, 2);
            block[offset + 6] = (byte) record.getType();
            block[offset + 7] = (byte) name.length;
            System.arraycopy(name, 0, block, offset + 8, name.length);
            lastOffset = offset;
            offset += length;
        }
        ByteUtils.toLittleEndian(block, TP_SIZE - lastOffset, lastOffset + 4, 2);
        blocks.add(block);
        inode(out, ino, true, (long) blocks.size() * TP_SIZE, blocks.size());
        for (final byte[] bytes : blocks) {
            out.write(bytes);
        }
    }

    /**
     * Writes the summary and the two bitmap segments required by the stream constructor.
     */
    private static void writeStart(final OutputStream out) throws IOException {
        out.write(createSummary(1));
        out.write(createSegment(DumpArchiveConstants.SEGMENT_TYPE.CLRI));
        out.write(createSegment(DumpArchiveConstants.SEGMENT_TYPE.BITS));
    }

    @Test
    void testCycleAfterParentWasResolved() throws IOException {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeStart(out);
        writeDirectory(out, 2, child(10, "a"));
        writeDirectory(out, 10, child(11, "b"), child(12, "c"));
        writeDirectory(out, 11);
        writeDirectory(out, 12, child(10, "back"));
        out.write(createSegment(DumpArchiveConstants.SEGMENT_TYPE.END));
        try (DumpArchiveInputStream in = DumpArchiveInputStream.builder().setByteArray(out.toByteArray()).get()) {
            assertEquals("", in.getNextEntry().getName());
            assertEquals("a/", in.getNextEntry().getName());
            assertEquals("a/b/", in.getNextEntry().getName());
            assertThrows(DumpArchiveException.class, in::getNextEntry);
        }
    }

    @Test
    void testCycleInPendingSubtree() throws IOException {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeStart(out);
        writeDirectory(out, 10, child(11, "b"));
        writeDirectory(out, 11, child(10, "a"));
        out.write(createSegment(DumpArchiveConstants.SEGMENT_TYPE.END));
        try (DumpArchiveInputStream in = DumpArchiveInputStream.builder().setByteArray(out.toByteArray()).get()) {
            assertThrows(DumpArchiveException.class, in::getNextEntry);
        }
    }

    @Test
    void testDeferredSubtreesAreReturnedOnceInPathOrder() throws IOException {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeStart(out);
        writeDirectory(out, 13);
        writeDirectory(out, 11, child(13, "leaf"));
        writeDirectory(out, 12);
        writeDirectory(out, 10, child(12, "z"), child(11, "b"));
        writeDirectory(out, 2, child(10, "a"));
        out.write(createSegment(DumpArchiveConstants.SEGMENT_TYPE.END));
        assertEquals(Arrays.asList("", "a/", "a/b/", "a/b/leaf/", "a/z/"), names(out.toByteArray()));
    }

    @Test
    void testDirectoryContinuationResolvesPendingEntries() throws IOException {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeStart(out);
        writeDirectory(out, 10);
        final ByteArrayOutputStream first = new ByteArrayOutputStream();
        writeDirectory(first, 2);
        final byte[] inodeSegment = first.toByteArray();
        ByteUtils.toLittleEndian(inodeSegment, 2 * TP_SIZE, 40, 8);
        ByteUtils.toLittleEndian(inodeSegment, DumpArchiveUtil.calculateChecksum(inodeSegment), 28, 4);
        out.write(inodeSegment);
        final ByteArrayOutputStream continuation = new ByteArrayOutputStream();
        writeDirectory(continuation, 2, child(10, "late"));
        final byte[] addressSegment = continuation.toByteArray();
        ByteUtils.toLittleEndian(addressSegment, DumpArchiveConstants.SEGMENT_TYPE.ADDR.code, 0, 4);
        ByteUtils.toLittleEndian(addressSegment, DumpArchiveUtil.calculateChecksum(addressSegment), 28, 4);
        out.write(addressSegment);
        out.write(createSegment(DumpArchiveConstants.SEGMENT_TYPE.END));
        assertEquals(Arrays.asList("", "late/"), names(out.toByteArray()));
    }

    @Test
    void testFileHardLinkUsesLatestNameAndPreservesData() throws IOException {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeStart(out);
        writeDirectory(out, 2, child(10, "a"), child(11, "b"));
        writeDirectory(out, 10, new Dirent(12, 0, 8, "first"));
        writeDirectory(out, 11, new Dirent(12, 0, 8, "second"));
        final byte[] contents = "contents".getBytes(StandardCharsets.UTF_8);
        inode(out, 12, false, contents.length, 1);
        final byte[] block = new byte[TP_SIZE];
        System.arraycopy(contents, 0, block, 0, contents.length);
        out.write(block);
        out.write(createSegment(DumpArchiveConstants.SEGMENT_TYPE.END));
        try (DumpArchiveInputStream in = DumpArchiveInputStream.builder().setByteArray(out.toByteArray()).get()) {
            assertEquals("", in.getNextEntry().getName());
            assertEquals("a/", in.getNextEntry().getName());
            assertEquals("b/", in.getNextEntry().getName());
            assertEquals("b/second", in.getNextEntry().getName());
            assertArrayEquals(contents, IOUtils.toByteArray(in));
            assertNull(in.getNextEntry());
        }
    }

    @Test
    void testReparentedPendingSubtreeResolves() throws IOException {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeStart(out);
        writeDirectory(out, 11);
        writeDirectory(out, 10, child(11, "leaf"));
        writeDirectory(out, 99, child(10, "old"));
        writeDirectory(out, 2, child(10, "new"));
        out.write(createSegment(DumpArchiveConstants.SEGMENT_TYPE.END));
        assertEquals(Arrays.asList("", "new/", "new/leaf/"), names(out.toByteArray()));
    }

    @Test
    void testReparentingPreservesPendingSiblings() throws IOException {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeStart(out);
        writeDirectory(out, 11);
        writeDirectory(out, 12);
        writeDirectory(out, 10, child(11, "b"), child(12, "c"));
        writeDirectory(out, 99, child(10, "old"));
        writeDirectory(out, 2, child(11, "moved-leaf"), child(99, "late"));
        out.write(createSegment(DumpArchiveConstants.SEGMENT_TYPE.END));
        assertEquals(Arrays.asList("", "late/", "late/old/", "late/old/c/", "moved-leaf/"), names(out.toByteArray()));
    }

    @Test
    void testResolvedSubtreeBecomesPendingAfterReparenting() throws IOException {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeStart(out);
        writeDirectory(out, 2, child(10, "a"), child(20, "parent"));
        writeDirectory(out, 10, child(11, "leaf"));
        writeDirectory(out, 99, child(10, "moved"));
        writeDirectory(out, 11);
        writeDirectory(out, 20, child(99, "late"));
        out.write(createSegment(DumpArchiveConstants.SEGMENT_TYPE.END));
        assertEquals(Arrays.asList("", "a/", "parent/", "parent/late/", "parent/late/moved/leaf/"), names(out.toByteArray()));
    }

    @Test
    void testRenamedParentIsReadFromCurrentRelationships() throws IOException {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeStart(out);
        writeDirectory(out, 2, child(10, "old"));
        writeDirectory(out, 10, child(11, "first"), child(12, "second"));
        writeDirectory(out, 11);
        writeDirectory(out, 2, child(10, "new"));
        writeDirectory(out, 12);
        out.write(createSegment(DumpArchiveConstants.SEGMENT_TYPE.END));
        assertEquals(Arrays.asList("", "old/", "old/first/", "", "new/second/"), names(out.toByteArray()));
    }

    @ParameterizedTest
    @ValueSource(strings = { "deep", "unresolved", "reverse", "reparent", "toggle" })
    void testResourceBounds(final String scenario, @TempDir final Path directory) throws Exception {
        final Path archive = directory.resolve("paths.dump");
        try (OutputStream out = Files.newOutputStream(archive)) {
            writeStart(out);
            if ("deep".equals(scenario)) {
                // All names fit the default length limit, but caching every full parent path would retain about 100 million characters.
                for (int ino = 2; ino < 10002; ino++) {
                    writeDirectory(out, ino, ino < 10001 ? new Dirent[] { child(ino + 1, "a") } : new Dirent[0]);
                }
            } else if ("reverse".equals(scenario)) {
                // Incomplete children-first trees must not repeatedly scan or copy the growing collection of pending entries.
                for (int ino = 20002; ino > 2; ino--) {
                    writeDirectory(out, ino, ino < 20002 ? new Dirent[] { child(ino + 1, "a") } : new Dirent[0]);
                }
            } else if ("reparent".equals(scenario) || "toggle".equals(scenario)) {
                if ("toggle".equals(scenario)) {
                    writeDirectory(out, 2, child(10, "branch"), child(20, "a"));
                } else {
                    writeDirectory(out, 2, child(10, "branch"), child(20, "a"), child(21, "b"));
                }
                final Dirent[] descendants = new Dirent[20000];
                for (int i = 0; i < descendants.length; i++) {
                    descendants[i] = child(40000 + i, "x" + i);
                }
                writeDirectory(out, 10, descendants);
                for (int i = 0; i < 1000; i++) {
                    writeDirectory(out, i % 2 == 0 ? 20 : 21, child(10, "moved"));
                }
            } else {
                for (int ino = 10000; ino < 10512; ino++) {
                    writeDirectory(out, ino, child(ino + 1, "a"));
                }
                final Dirent[] leaves = new Dirent[512];
                for (int i = 0; i < leaves.length; i++) {
                    leaves[i] = child(30000 + i, "p" + i);
                }
                writeDirectory(out, 10512, leaves);
                for (final Dirent leaf : leaves) {
                    writeDirectory(out, leaf.getIno());
                }
                final Dirent[] unrelated = new Dirent[20000];
                for (int i = 0; i < unrelated.length; i++) {
                    unrelated[i] = child(50000 + i, "x");
                }
                writeDirectory(out, 2, unrelated);
            }
            out.write(createSegment(DumpArchiveConstants.SEGMENT_TYPE.END));
        }
        final Path output = directory.resolve("probe.log");
        final String java = Paths.get(System.getProperty("java.home"), "bin", SystemUtils.IS_OS_WINDOWS ? "java.exe" : "java").toString();
        final String classpath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        final Process process = new ProcessBuilder(java, "-Xmx64m", "-cp", classpath, PathProbe.class.getName(), archive.toString(), scenario)
                .redirectErrorStream(true).redirectOutput(output.toFile()).start();
        try {
            assertTrue(process.waitFor(30, TimeUnit.SECONDS), "Path resolution probe timed out: " + scenario);
            assertEquals(0, process.exitValue(), () -> {
                try {
                    return new String(Files.readAllBytes(output), StandardCharsets.UTF_8);
                } catch (final IOException e) {
                    return e.toString();
                }
            });
        } finally {
            process.destroyForcibly();
        }
    }
}
