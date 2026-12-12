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
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import org.apache.commons.compress.utils.ByteUtils;
import org.apache.commons.lang3.StringUtils;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Threads;
import org.openjdk.jmh.annotations.Warmup;
import org.openjdk.jmh.infra.Blackhole;

/**
 * Measures complete dump parsing, including deferred directory path resolution.
 *
 * <p>
 * Run with {@code mvn clean test -Pbenchmark -Dbenchmark=DumpArchiveInputStreamBenchmark -Djacoco.skip=true}.
 * Compare the same benchmark and parameters on both revisions using the same JDK and heap. Each operation parses one complete archive from memory.
 * Fixture construction and correctness checks run only during trial setup. Use JMH's {@code -prof gc} option to measure allocation per operation;
 * this measures allocation, not peak retained heap. Coverage agents should not be enabled during measurement.
 * </p>
 *
 * @since 1.29.0
 */
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(value = 3, jvmArgsAppend = { "-Xms256m", "-Xmx256m" })
@Threads(1)
public class DumpArchiveInputStreamBenchmark {

    /**
     * Builds directory-only fixtures and independently records the expected inode-to-path mapping.
     */
    private static final class ArchiveFixture {

        private final ByteArrayOutputStream out = new ByteArrayOutputStream();
        private final Map<Integer, String> expectedNames = new HashMap<>();

        /**
         * Writes the tape summary and bitmap segments required by the reader.
         *
         * @throws IOException on an output error.
         */
        private ArchiveFixture() throws IOException {
            final byte[] summary = createSummary(1);
            ByteUtils.toLittleEndian(summary, DumpArchiveConstants.SEGMENT_TYPE.TAPE.code, 0, 4);
            ByteUtils.toLittleEndian(summary, DumpArchiveUtil.calculateChecksum(summary), 28, 4);
            out.write(summary);
            out.write(createSegment(DumpArchiveConstants.SEGMENT_TYPE.CLRI));
            out.write(createSegment(DumpArchiveConstants.SEGMENT_TYPE.BITS));
        }

        /**
         * Writes a directory inode and its padded data blocks, recording the expected returned name.
         *
         * @param ino          the directory inode.
         * @param expectedName the normalized path expected from the reader.
         * @param entries      the direct children.
         * @throws IOException on an output error.
         */
        private void directory(final int ino, final String expectedName, final Dirent... entries) throws IOException {
            final List<byte[]> blocks = new ArrayList<>();
            byte[] block = new byte[TP_SIZE];
            int offset = 0;
            int lastOffset = 0;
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
            final byte[] header = createSegment(DumpArchiveConstants.SEGMENT_TYPE.INODE);
            ByteUtils.toLittleEndian(header, ino, 20, 4);
            ByteUtils.toLittleEndian(header, 0x4000, 32, 2);
            ByteUtils.toLittleEndian(header, (long) blocks.size() * TP_SIZE, 40, 8);
            ByteUtils.toLittleEndian(header, blocks.size(), 160, 4);
            Arrays.fill(header, 164, 164 + blocks.size(), (byte) 1);
            ByteUtils.toLittleEndian(header, DumpArchiveUtil.calculateChecksum(header), 28, 4);
            out.write(header);
            for (final byte[] bytes : blocks) {
                out.write(bytes);
            }
            if (expectedNames.put(ino, expectedName) != null) {
                throw new IllegalArgumentException("Duplicate fixture inode: " + ino);
            }
        }

        /**
         * Completes the archive and checks all returned paths before any measurements.
         *
         * @return the validated archive bytes.
         * @throws IOException on an archive error.
         */
        private byte[] finish() throws IOException {
            out.write(createSegment(DumpArchiveConstants.SEGMENT_TYPE.END));
            final byte[] archive = out.toByteArray();
            final int expectedCount = expectedNames.size();
            int count = 0;
            try (DumpArchiveInputStream in = DumpArchiveInputStream.builder().setByteArray(archive).get()) {
                DumpArchiveEntry entry;
                while ((entry = in.getNextEntry()) != null) {
                    final String expectedName = expectedNames.remove(entry.getIno());
                    assertNotNull(expectedName, "Unexpected or duplicate inode: " + entry.getIno());
                    assertEquals(expectedName, entry.getName());
                    count++;
                }
            }
            assertEquals(expectedCount, count);
            assertTrue(expectedNames.isEmpty(), "Some fixture entries were not returned");
            return archive;
        }
    }

    /**
     * Holds one immutable archive per benchmark trial.
     *
     * @since 1.29.0
     */
    @State(Scope.Thread)
    public static class ArchiveState {

        /**
         * Selects delayed-parent resolution, children-first order, a resolved deep chain, or a shallow directory tree.
         *
         * @since 1.29.0
         */
        @Param({ "lateParent", "reverse", "deep", "shallow" })
        public String layout;

        /**
         * Scales the fixture. Late-parent fixtures have this depth and leaf count, plus 32 times as many unrelated entries. Reverse and deep fixtures
         * have eight times this depth; shallow fixtures have 32 times as many children. Supported values are 1 through 256.
         *
         * @since 1.29.0
         */
        @Param({ "16", "32", "64" })
        public int size;

        private byte[] archive;

        /**
         * Creates and validates the fixture without including that work in measured invocations.
         *
         * @throws IOException on an archive error.
         * @since 1.29.0
         */
        @Setup(Level.Trial)
        public void setup() throws IOException {
            if (size < 1 || size > 256) {
                throw new IllegalArgumentException("size must be between 1 and 256");
            }
            final ArchiveFixture fixture = new ArchiveFixture();
            switch (layout) {
            case "lateParent":
                writeLateParent(fixture, size);
                break;
            case "reverse":
                writeChain(fixture, size * 8, true);
                break;
            case "deep":
                writeChain(fixture, size * 8, false);
                break;
            case "shallow":
                writeShallow(fixture, size * 32);
                break;
            default:
                throw new IllegalArgumentException("Unknown layout: " + layout);
            }
            archive = fixture.finish();
        }
    }

    /**
     * Creates a child record whose parent is supplied by the enclosing directory.
     */
    private static Dirent child(final int ino, final String name) {
        return new Dirent(ino, 0, 4, name);
    }

    /**
     * Writes the same chain in parents-first or children-first order, including the root.
     */
    private static void writeChain(final ArchiveFixture fixture, final int depth, final boolean reverse) throws IOException {
        if (!reverse) {
            fixture.directory(2, "", child(3, "a"));
        }
        for (int i = 0; i < depth; i++) {
            final int level = reverse ? depth - 1 - i : i;
            final Dirent[] children = level + 1 < depth ? new Dirent[] { child(level + 4, "a") } : new Dirent[0];
            fixture.directory(level + 3, StringUtils.repeat("a/", level + 1), children);
        }
        if (reverse) {
            fixture.directory(2, "", child(3, "a"));
        }
    }

    /**
     * Writes an incomplete chain and its leaves, then unrelated root dirents, and finally the parent that makes the pending paths complete.
     */
    private static void writeLateParent(final ArchiveFixture fixture, final int size) throws IOException {
        final Dirent[] leaves = new Dirent[size];
        for (int i = 0; i < leaves.length; i++) {
            leaves[i] = child(size + 3 + i, "p" + i);
        }
        for (int i = 0; i < size; i++) {
            fixture.directory(i + 3, StringUtils.repeat("a/", i + 1), i + 1 < size ? new Dirent[] { child(i + 4, "a") } : leaves);
        }
        final String prefix = StringUtils.repeat("a/", size);
        for (final Dirent leaf : leaves) {
            fixture.directory(leaf.getIno(), prefix + leaf.getName() + "/");
        }
        final Dirent[] rootChildren = new Dirent[size * 32 + 1];
        for (int i = 0; i < rootChildren.length - 1; i++) {
            rootChildren[i] = child(size * 2 + 3 + i, "u" + i);
        }
        rootChildren[rootChildren.length - 1] = child(3, "a");
        fixture.directory(2, "", rootChildren);
        for (int i = 0; i < rootChildren.length - 1; i++) {
            fixture.directory(rootChildren[i].getIno(), rootChildren[i].getName() + "/");
        }
    }

    /**
     * Writes a root followed by its empty, immediately resolvable children.
     */
    private static void writeShallow(final ArchiveFixture fixture, final int count) throws IOException {
        final Dirent[] children = new Dirent[count];
        for (int i = 0; i < children.length; i++) {
            children[i] = child(i + 3, "d" + i);
        }
        fixture.directory(2, "", children);
        for (final Dirent entry : children) {
            fixture.directory(entry.getIno(), entry.getName() + "/");
        }
    }

    /**
     * Parses a fresh stream to EOF, consuming names without retaining entries or including disk I/O.
     *
     * @param state     the validated input archive.
     * @param blackhole consumes the parsed names.
     * @return the number of returned entries.
     * @throws IOException on an archive error.
     * @since 1.29.0
     */
    @Benchmark
    public int parse(final ArchiveState state, final Blackhole blackhole) throws IOException {
        int count = 0;
        try (DumpArchiveInputStream in = DumpArchiveInputStream.builder().setByteArray(state.archive).get()) {
            DumpArchiveEntry entry;
            while ((entry = in.getNextEntry()) != null) {
                blackhole.consume(entry.getName());
                count++;
            }
        }
        return count;
    }
}
