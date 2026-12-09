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

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Queue;
import java.util.Set;

import org.apache.commons.compress.MemoryLimitException;
import org.apache.commons.compress.archivers.AbstractArchiveBuilder;
import org.apache.commons.compress.archivers.ArchiveException;
import org.apache.commons.compress.archivers.ArchiveInputStream;
import org.apache.commons.compress.archivers.zip.ZipEncoding;
import org.apache.commons.compress.archivers.zip.ZipEncodingHelper;
import org.apache.commons.compress.utils.ArchiveUtils;
import org.apache.commons.io.IOUtils;

/**
 * The DumpArchiveInputStream reads a Unix dump archive as an InputStream. Methods are provided to position at each successive entry in the archive, and the
 * read each entry as a normal input stream using read().
 * <p>
 * There doesn't seem to exist a hint on the encoding of string values in any piece documentation. Given the main purpose of dump/restore is backing up a system
 * it seems very likely the format uses the current default encoding of the system.
 * </p>
 * @NotThreadSafe
 * @since 1.3
 */
public class DumpArchiveInputStream extends ArchiveInputStream<DumpArchiveEntry> {

    /**
     * Builds a new {@link DumpArchiveInputStream}.
     * <p>
     *     For example:
     * </p>
     * <pre>{@code
     * DumpArchiveInputStream in = DumpArchiveInputStream.builder()
     *     .setPath(inputPath)
     *     .get();
     * }</pre>
     *
     * @since 1.29.0
     */
    public static final class Builder extends AbstractArchiveBuilder<DumpArchiveInputStream, Builder> {

        private Builder() {
        }

        @Override
        public DumpArchiveInputStream get() throws IOException {
            return new DumpArchiveInputStream(this);
        }
    }

    private static final String CURRENT_PATH_SEGMENT = ".";
    private static final String PARENT_PATH_SEGMENT = "..";

    /**
     * Creates a new builder.
     *
     * @return A new builder.
     * @since 1.29.0
     */
    public static Builder builder() {
        return new Builder();
    }

    /**
     * Look at the first few bytes of the file to decide if it's a dump archive. With 32 bytes we can look at the magic value, with a full 1k we can verify the
     * checksum.
     *
     * @param buffer data to match.
     * @param length length of data.
     * @return whether the buffer seems to contain dump data.
     */
    public static boolean matches(final byte[] buffer, final int length) {
        // do we have enough of the header?
        if (length < 32) {
            return false;
        }

        // this is the best test
        if (length >= DumpArchiveConstants.TP_SIZE) {
            return DumpArchiveUtil.verify(buffer);
        }

        // this will work in a pinch.
        return DumpArchiveConstants.NFS_MAGIC == DumpArchiveUtil.convert32(buffer, 24);
    }

    private final DumpArchiveSummary summary;
    private DumpArchiveEntry active;
    private boolean isClosed;
    private boolean eof;
    private long entrySize;
    private long entryOffset;
    private int readIdx;
    private final byte[] readBuf = new byte[DumpArchiveConstants.TP_SIZE];
    private byte[] blockBuffer;
    private int recordOffset;
    private long filepos;

    /**
     * TapeInputStream is the raw input.
     */
    protected TapeInputStream raw;

    /** Map of ino -> dirent entry. We can use this to reconstruct full paths. */
    private final Map<Integer, Dirent> names = new HashMap<>();

    /** Map of ino -> (directory) entry when we're missing one or more elements in the path. */
    private final Map<Integer, DumpArchiveEntry> pending = new HashMap<>();

    /**
     * Number of direct children by parent ino, used to avoid unnecessary cycle checks for leaf nodes.
     */
    private final Map<Integer, Integer> childCounts = new HashMap<>();

    /**
     * Direct children with pending entries in their subtrees. Resolved or otherwise unneeded branches are not indexed here.
     */
    private final Map<Integer, Set<Integer>> pendingChildren = new HashMap<>();

    /** Queue of (directory) entries where we now have the full path. */
    private final Queue<DumpArchiveEntry> queue;

    /**
     * The encoding to use for file names and labels.
     */
    private final ZipEncoding zipEncoding;

    private DumpArchiveInputStream(final Builder builder) throws IOException {
        super(builder);
        this.raw = new TapeInputStream(in);
        this.eof = false;
        this.zipEncoding = ZipEncodingHelper.getZipEncoding(builder.getCharset());

        // read header, verify it's a dump archive.
        final byte[] headerBytes = raw.readRecord();

        if (!DumpArchiveUtil.verify(headerBytes)) {
            throw new UnrecognizedFormatException();
        }

        // get summary information
        summary = new DumpArchiveSummary(headerBytes, this.zipEncoding);

        // reset buffer with actual block size.
        raw.resetBlockSize(summary.getNTRec(), summary.isCompressed());

        // allocate our read buffer.
        blockBuffer = new byte[4 * DumpArchiveConstants.TP_SIZE];

        // skip past CLRI and BITS segments since we don't handle them yet.
        readCLRI();
        readBITS();

        // put in a dummy record for the root node.
        final Dirent root = new Dirent(2, 2, 4, CURRENT_PATH_SEGMENT);
        names.put(2, root);

        // use priority based on queue to ensure parent directories are
        // released first.
        queue = new PriorityQueue<>(10, (p, q) -> {
            if (p.getOriginalName() == null || q.getOriginalName() == null) {
                return Integer.MAX_VALUE;
            }

            return p.getOriginalName().compareTo(q.getOriginalName());
        });
    }

    /**
     * Constructor using the platform's default encoding for file names.
     *
     * <p>Since 1.29.0: throws {@link IOException}.</p>
     *
     * @param is stream to read from.
     * @throws IOException on error.
     */
    public DumpArchiveInputStream(final InputStream is) throws IOException {
        this(builder().setInputStream(is));
    }

    /**
     * Constructs a new instance.
     *
     * <p>Since 1.29.0: throws {@link IOException}.</p>
     *
     * @param is       stream to read from.
     * @param encoding The encoding to use for file names, use null for the platform's default encoding.
     * @throws IOException on error.
     * @since 1.6
     * @deprecated Since 1.29.0, use {@link #builder()}.
     */
    @Deprecated
    public DumpArchiveInputStream(final InputStream is, final String encoding) throws IOException {
        this(builder().setInputStream(is).setCharset(encoding));
    }

    /**
     * Registers a pending entry once, replacing an earlier entry for the same inode if necessary.
     *
     * @param entry the entry whose path is incomplete.
     */
    private void addPendingEntry(final DumpArchiveEntry entry) {
        pending.put(entry.getIno(), entry);
        addPendingPath(entry.getIno());
    }

    /**
     * Indexes a pending path up to its first missing ancestor or already indexed edge.
     *
     * <p>
     * An existing indexed edge leads to an incomplete path: complete branches are removed during resolution. Reaching one therefore needs no further
     * ancestor walk. This method is called only when registering an incomplete entry or changing a directory relationship, never while draining resolved
     * entries.
     * </p>
     *
     * @param startIno the inode whose pending subtree needs to be indexed.
     * @return whether the path now reaches a self-parented root.
     */
    private boolean addPendingPath(final int startIno) {
        for (int ino = startIno;;) {
            final Dirent dirent = names.get(ino);
            if (dirent == null) {
                return false;
            }
            final int parentIno = dirent.getParentIno();
            if (parentIno == ino) {
                return true;
            }
            if (!pendingChildren.computeIfAbsent(parentIno, key -> new HashSet<>()).add(ino)) {
                return false;
            }
            ino = parentIno;
        }
    }

    private DumpArchiveEntry checkEntry(final DumpArchiveEntry entry) throws ArchiveException, MemoryLimitException {
        ArchiveUtils.checkEntryNameLength(entry.getName().length(), getMaxEntryNameLength(), "DUMP");
        return entry;
    }

    /**
     * Closes the stream for this entry.
     */
    @Override
    public void close() throws IOException {
        if (!isClosed) {
            isClosed = true;
            raw.close();
        }
    }

    @Override
    public long getBytesRead() {
        return raw.getBytesRead();
    }

    @Deprecated
    @Override
    public int getCount() {
        return (int) getBytesRead();
    }

    /**
     * Reads the next entry.
     *
     * @return The next entry.
     * @throws IOException on error.
     * @deprecated Use {@link #getNextEntry()}.
     */
    @Deprecated
    public DumpArchiveEntry getNextDumpEntry() throws IOException {
        return getNextEntry();
    }

    @Override
    public DumpArchiveEntry getNextEntry() throws IOException {
        DumpArchiveEntry entry = null;
        String path = null;

        // is there anything in the queue?
        if (!queue.isEmpty()) {
            return checkEntry(queue.remove());
        }

        while (entry == null) {
            if (eof) {
                return null;
            }

            // skip any remaining records in this segment for prior file.
            // we might still have holes... easiest to do it
            // block by block. We may want to revisit this if
            // the unnecessary decompression time adds up.
            if (active.getHeaderCount() >= DumpArchiveEntry.TapeSegmentHeader.CDATA_LEN) {
                throw new ArchiveException("Header count");
            }
            while (readIdx < active.getHeaderCount()) {
                if (!active.isSparseRecord(readIdx++) && raw.skip(DumpArchiveConstants.TP_SIZE) == -1) {
                    throw new EOFException();
                }
            }

            readIdx = 0;
            filepos = raw.getBytesRead();

            byte[] headerBytes = raw.readRecord();

            if (!DumpArchiveUtil.verify(headerBytes)) {
                throw new InvalidFormatException();
            }

            active = DumpArchiveEntry.parse(headerBytes);

            // skip any remaining segments for prior file.
            while (DumpArchiveConstants.SEGMENT_TYPE.ADDR == active.getHeaderType()) {
                if (raw.skip((long) DumpArchiveConstants.TP_SIZE * (active.getHeaderCount() - active.getHeaderHoles())) == -1) {
                    throw new EOFException();
                }

                filepos = raw.getBytesRead();
                headerBytes = raw.readRecord();

                if (!DumpArchiveUtil.verify(headerBytes)) {
                    throw new InvalidFormatException();
                }

                active = DumpArchiveEntry.parse(headerBytes);
            }

            // check if this is an end-of-volume marker.
            if (DumpArchiveConstants.SEGMENT_TYPE.END == active.getHeaderType()) {
                eof = true;

                return null;
            }

            entry = active;

            if (entry.isDirectory()) {
                readDirectoryEntry(active);

                // now we create an empty InputStream.
                entryOffset = 0;
                entrySize = 0;
                readIdx = active.getHeaderCount();
            } else {
                entryOffset = 0;
                entrySize = active.getEntrySize();
                readIdx = 0;
            }

            recordOffset = readBuf.length;

            path = getPath(entry);

            if (path == null) {
                entry = null;
            }
        }

        entry.setName(path);
        entry.setSimpleName(names.get(entry.getIno()).getName());
        entry.setOffset(filepos);

        return checkEntry(entry);
    }

    /**
     * Gets full path for specified archive entry, or null if there's a gap.
     *
     * @param entry The entry to query.
     * @return full path for specified archive entry, or null if there's a gap.
     */
    private String getPath(final DumpArchiveEntry entry) {
        // putDirent() rejects cycles, so a path ends at a missing ancestor or a self-parented root.
        final Deque<String> elements = new ArrayDeque<>();
        for (Dirent dirent = names.get(entry.getIno());; dirent = names.get(dirent.getParentIno())) {
            if (dirent == null) {
                addPendingEntry(entry);
                return null;
            }
            elements.push(dirent.getName());
            if (dirent.getIno() == dirent.getParentIno()) {
                break;
            }
        }
        return String.join("/", elements);
    }

    /**
     * Gets the archive summary information.
     *
     * @return The summary.
     */
    public DumpArchiveSummary getSummary() {
        return summary;
    }

    /**
     * Records a directory relationship and resolves entries whose parent chains become complete.
     *
     * <p>
     * Only branches containing pending entries are indexed and retried. A changed relationship reconnects the affected branch without rescanning its
     * descendants. Full paths are constructed only for entries being returned or queued.
     * </p>
     *
     * @param dirent the directory relationship to record.
     * @throws DumpArchiveException if the relationship introduces a cycle.
     */
    private void putDirent(final Dirent dirent) throws DumpArchiveException {
        final int ino = dirent.getIno();
        final int parentIno = dirent.getParentIno();
        final Dirent previous = names.get(ino);
        if (previous != null && previous.getParentIno() == parentIno) {
            names.put(ino, dirent);
            return;
        }
        // A new edge can close a cycle only if this inode already has children. Self-parented roots are supported by getPath().
        if (ino != parentIno && childCounts.containsKey(ino)) {
            for (int ancestor = parentIno;;) {
                if (ancestor == ino) {
                    throw new DumpArchiveException("Duplicate node " + ino);
                }
                final Dirent parent = names.get(ancestor);
                if (parent == null || parent.getIno() == parent.getParentIno()) {
                    break;
                }
                ancestor = parent.getParentIno();
            }
        }
        final boolean hasPendingEntries = pending.containsKey(ino) || pendingChildren.containsKey(ino);
        if (hasPendingEntries) {
            removePendingPath(ino);
        }
        if (previous != null && previous.getParentIno() != ino) {
            childCounts.compute(previous.getParentIno(), (key, count) -> count == 1 ? null : count - 1);
        }
        names.put(ino, dirent);
        if (ino != parentIno) {
            childCounts.merge(parentIno, 1, Integer::sum);
        }
        if (hasPendingEntries && addPendingPath(ino)) {
            resolvePendingEntries(ino);
        }
    }

    /**
     * {@inheritDoc}
     *
     * <p>This method is aware of the boundaries of the current entry in the archive and will deal with them as if they were this stream's start and EOF.</p>
     */
    @Override
    public int read(final byte[] buf, int off, int len) throws IOException {
        IOUtils.checkFromIndexSize(buf, off, len);
        if (len == 0) {
            return 0;
        }
        int totalRead = 0;
        if (eof || isClosed || entryOffset >= entrySize) {
            return -1;
        }
        ArchiveException.requireNonNull(active, "No current dump entry");
        if (len + entryOffset > entrySize) {
            len = (int) (entrySize - entryOffset);
        }
        while (len > 0) {
            final int sz = Math.min(len, readBuf.length - recordOffset);
            // copy any data we have
            if (recordOffset + sz <= readBuf.length) {
                System.arraycopy(readBuf, recordOffset, buf, off, sz);
                totalRead += sz;
                recordOffset += sz;
                len -= sz;
                off += sz;
            }
            // load next block if necessary.
            if (len > 0) {
                if (readIdx >= 512) {
                    final byte[] headerBytes = raw.readRecord();
                    if (!DumpArchiveUtil.verify(headerBytes)) {
                        throw new InvalidFormatException();
                    }
                    active = DumpArchiveEntry.parse(headerBytes);
                    readIdx = 0;
                }
                if (!active.isSparseRecord(readIdx++)) {
                    final int r = raw.read(readBuf, 0, readBuf.length);
                    if (r != readBuf.length) {
                        throw new EOFException();
                    }
                } else {
                    Arrays.fill(readBuf, (byte) 0);
                }
                recordOffset = 0;
            }
        }
        entryOffset += totalRead;
        return totalRead;
    }

    /**
     * Reads BITS segment.
     */
    private void readBITS() throws IOException {
        final byte[] buffer = raw.readRecord();

        if (!DumpArchiveUtil.verify(buffer)) {
            throw new InvalidFormatException();
        }

        active = DumpArchiveEntry.parse(buffer);

        if (DumpArchiveConstants.SEGMENT_TYPE.BITS != active.getHeaderType()) {
            throw new InvalidFormatException();
        }

        // we don't do anything with this yet.
        if (raw.skip((long) DumpArchiveConstants.TP_SIZE * active.getHeaderCount()) == -1) {
            throw new EOFException();
        }
        readIdx = active.getHeaderCount();
    }

    /**
     * Reads CLRI (deleted inode) segment.
     */
    private void readCLRI() throws IOException {
        final byte[] buffer = raw.readRecord();

        if (!DumpArchiveUtil.verify(buffer)) {
            throw new InvalidFormatException();
        }

        active = DumpArchiveEntry.parse(buffer);

        if (DumpArchiveConstants.SEGMENT_TYPE.CLRI != active.getHeaderType()) {
            throw new InvalidFormatException();
        }

        // we don't do anything with this yet.
        if (raw.skip((long) DumpArchiveConstants.TP_SIZE * active.getHeaderCount()) == -1) {
            throw new EOFException();
        }
        readIdx = active.getHeaderCount();
    }

    /**
     * Reads directory entry.
     */
    private void readDirectoryEntry(DumpArchiveEntry entry) throws IOException {
        long size = entry.getEntrySize();
        boolean first = true;

        while (first || DumpArchiveConstants.SEGMENT_TYPE.ADDR == entry.getHeaderType()) {
            // read the header that we just peeked at.
            if (!first) {
                raw.readRecord();
            }

            if (!names.containsKey(entry.getIno()) && DumpArchiveConstants.SEGMENT_TYPE.INODE == entry.getHeaderType()) {
                addPendingEntry(entry);
            }

            final int datalen = DumpArchiveConstants.TP_SIZE * entry.getHeaderCount();

            if (blockBuffer.length < datalen) {
                blockBuffer = org.apache.commons.compress.utils.IOUtils.readRange(raw, datalen);
                if (blockBuffer.length != datalen) {
                    throw new EOFException();
                }
            } else if (raw.read(blockBuffer, 0, datalen) != datalen) {
                throw new EOFException();
            }

            int recLen = 0;

            for (int i = 0; i < datalen - 8 && i < size - 8; i += recLen) {
                final int ino = DumpArchiveUtil.convert32(blockBuffer, i);
                recLen = DumpArchiveUtil.convert16(blockBuffer, i + 4);
                if (recLen == 0) {
                    throw new DumpArchiveException("recLen cannot be 0");
                }

                final byte type = blockBuffer[i + 6];

                final String name = DumpArchiveUtil.decode(zipEncoding, blockBuffer, i + 8, Byte.toUnsignedInt(blockBuffer[i + 7]));
                if (CURRENT_PATH_SEGMENT.equals(name) || PARENT_PATH_SEGMENT.equals(name)) {
                    // do nothing...
                    continue;
                }

                final Dirent d = new Dirent(ino, entry.getIno(), type, name);

                putDirent(d);
            }

            final byte[] peekBytes = raw.peek();

            if (!DumpArchiveUtil.verify(peekBytes)) {
                throw new InvalidFormatException();
            }

            entry = DumpArchiveEntry.parse(peekBytes);
            first = false;
            size -= DumpArchiveConstants.TP_SIZE;
        }
    }

    /**
     * Detaches an indexed branch, pruning ancestors that no longer lead to any pending entry.
     *
     * @param startIno the inode whose old parent connection is no longer needed.
     */
    private void removePendingPath(final int startIno) {
        for (int ino = startIno;;) {
            final Dirent dirent = names.get(ino);
            if (dirent == null || dirent.getParentIno() == ino) {
                return;
            }
            final int parentIno = dirent.getParentIno();
            final Set<Integer> siblings = pendingChildren.get(parentIno);
            siblings.remove(ino);
            if (!siblings.isEmpty()) {
                return;
            }
            pendingChildren.remove(parentIno);
            if (pending.containsKey(parentIno)) {
                return;
            }
            ino = parentIno;
        }
    }

    /**
     * Resolves pending entries in a subtree whose parent chain is complete, skipping branches without pending entries.
     *
     * @param ino the root of the newly resolved subtree.
     */
    private void resolvePendingEntries(final int ino) {
        removePendingPath(ino);
        final Deque<Integer> remaining = new ArrayDeque<>();
        remaining.add(ino);
        while (!remaining.isEmpty()) {
            final int next = remaining.removeFirst();
            final DumpArchiveEntry entry = pending.remove(next);
            if (entry != null) {
                entry.setName(getPath(entry));
                entry.setSimpleName(names.get(next).getName());
                queue.add(entry);
            }
            final Set<Integer> descendants = pendingChildren.remove(next);
            if (descendants != null) {
                remaining.addAll(descendants);
            }
        }
    }
}
