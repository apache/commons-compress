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

import java.io.EOFException;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.zip.CRC32;
import java.util.zip.ZipException;

import org.apache.commons.io.function.IOSupplier;

/**
 * A ZIP archive of {@link ZipMethod#STORED STORED} entries whose layout is computed up front from entry metadata, so that any byte range of the archive can
 * be written on demand.
 * <p>
 * Every entry must declare its size and CRC-32 before the archive is built. With that information, the position of every header and every entry's data is
 * known in advance, and so is the total size of the archive. {@link #writeTo(OutputStream, long, long)} then writes any requested range: headers are
 * generated on the fly, and entry content is read only for the part of an entry that falls inside the range.
 * </p>
 * <p>
 * A typical use is serving a ZIP archive over HTTP with support for {@code Range} requests (resumable downloads) without creating the archive on disk or in
 * memory. The server answers a {@code HEAD} request with {@link #getSize()}, and answers {@code Range: bytes=start-end} with
 * {@code writeTo(out, start, end - start + 1)}. Because the same metadata always produces the same bytes, a client that resumes a download receives exactly
 * the bytes it is missing.
 * </p>
 * <p>
 * Entry content is opened through an {@link IOSupplier} of {@link SeekableByteChannel} each time it is needed. The content must not change while the archive
 * is in use: when a write covers the complete data of an entry, its size and CRC-32 are verified, and a mismatch causes a {@link ZipException}. At that point
 * part of the archive has already been written, so callers must treat the output as broken (for example, by aborting the HTTP response).
 * </p>
 * <p>
 * File names are encoded in UTF-8 and the language encoding flag is set. Zip64 extensions are used according to the configured {@link Zip64Mode}.
 * </p>
 * <p>
 * Example:
 * </p>
 * <pre>{@code
 * StoredZipArchive archive = StoredZipArchive.builder()
 *     .addEntry("a.pdf", pathA, crcA)
 *     .addEntry("b.pdf", pathB, crcB)
 *     .get();
 * long size = archive.getSize();
 * // Write bytes 1000 to 1999 (inclusive) of the archive.
 * archive.writeTo(outputStream, 1000, 1000);
 * }</pre>
 * <p>
 * Instances are immutable. {@link #writeTo(OutputStream, long, long)} can be called concurrently as long as each call to the content suppliers returns an
 * independent channel.
 * </p>
 *
 * @since 1.29.0
 */
public final class StoredZipArchive {

    /**
     * Builds a {@link StoredZipArchive}.
     */
    public static final class Builder {

        private final List<Entry> entries = new ArrayList<>();
        private Zip64Mode zip64Mode = Zip64Mode.AsNeeded;
        private boolean verifyContent = true;
        private int bufferSize = DEFAULT_BUFFER_SIZE;

        private Builder() {
            // use StoredZipArchive.builder()
        }

        /**
         * Adds an entry whose content is read from a file.
         * <p>
         * The size and last modified time are read from the file system when this method is called. The file is opened again each time its content is
         * written, and it must not change in the meantime.
         * </p>
         *
         * @param name  the entry name, encoded in UTF-8. The encoded name must not be longer than 65535 bytes.
         * @param path  the file providing the content.
         * @param crc32 the CRC-32 of the file content, in the range 0 to 0xFFFFFFFF.
         * @return {@code this} instance.
         * @throws IOException if the size or last modified time of the file can't be read.
         */
        public Builder addEntry(final String name, final Path path, final long crc32) throws IOException {
            Objects.requireNonNull(path, "path");
            return addEntry(name, Files.size(path), crc32, Files.getLastModifiedTime(path).toMillis(), () -> Files.newByteChannel(path, StandardOpenOption.READ));
        }

        /**
         * Adds an entry.
         *
         * @param name               the entry name, encoded in UTF-8. The encoded name must not be longer than 65535 bytes.
         * @param size               the size of the content in bytes.
         * @param crc32              the CRC-32 of the content, in the range 0 to 0xFFFFFFFF.
         * @param lastModifiedMillis the last modified time in milliseconds since the epoch, stored as a DOS date and time in the default time zone.
         * @param content            opens a channel positioned at the start of the content. The caller of the supplier closes the channel.
         * @return {@code this} instance.
         * @throws IllegalArgumentException if the name is too long, the size is negative, or the CRC-32 is out of range.
         */
        public Builder addEntry(final String name, final long size, final long crc32, final long lastModifiedMillis,
                final IOSupplier<SeekableByteChannel> content) {
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(content, "content");
            final byte[] encodedName = name.getBytes(StandardCharsets.UTF_8);
            if (encodedName.length > ZipConstants.ZIP64_MAGIC_SHORT) {
                throw new IllegalArgumentException("Entry name is longer than 65535 bytes: " + encodedName.length);
            }
            if (size < 0) {
                throw new IllegalArgumentException("Size must not be negative: " + size);
            }
            if (crc32 < 0 || crc32 > ZipConstants.ZIP64_MAGIC) {
                throw new IllegalArgumentException("CRC-32 must be in the range 0 to 0xFFFFFFFF: " + crc32);
            }
            final byte[] dosTime = new byte[ZipConstants.WORD];
            ZipUtil.toDosTime(lastModifiedMillis, dosTime, 0);
            entries.add(new Entry(name, encodedName, size, crc32, ZipLong.getValue(dosTime), content));
            return this;
        }

        /**
         * Builds the archive layout.
         *
         * @return a new archive.
         * @throws Zip64RequiredException if the archive needs Zip64 extensions and the mode is {@link Zip64Mode#Never}.
         */
        public StoredZipArchive get() throws Zip64RequiredException {
            return new StoredZipArchive(this);
        }

        /**
         * Sets the size of the buffer used to copy entry content, 8192 bytes by default.
         *
         * @param bufferSize the buffer size in bytes, at least 1.
         * @return {@code this} instance.
         * @throws IllegalArgumentException if the buffer size is less than 1.
         */
        public Builder setBufferSize(final int bufferSize) {
            if (bufferSize < 1) {
                throw new IllegalArgumentException("Buffer size must be at least 1: " + bufferSize);
            }
            this.bufferSize = bufferSize;
            return this;
        }

        /**
         * Sets whether to verify the size and CRC-32 of entry content while writing it, {@code true} by default.
         * <p>
         * The size of the channel is checked each time content is written. The CRC-32 can only be checked when a write covers the complete data of an
         * entry.
         * </p>
         *
         * @param verifyContent whether to verify entry content.
         * @return {@code this} instance.
         */
        public Builder setVerifyContent(final boolean verifyContent) {
            this.verifyContent = verifyContent;
            return this;
        }

        /**
         * Sets when to use Zip64 extensions, {@link Zip64Mode#AsNeeded} by default.
         * <p>
         * {@link Zip64Mode#AlwaysWithCompatibility} uses Zip64 sizes for all entries and Zip64 local header offsets only where needed.
         * </p>
         *
         * @param zip64Mode the Zip64 mode.
         * @return {@code this} instance.
         */
        public Builder setZip64Mode(final Zip64Mode zip64Mode) {
            this.zip64Mode = Objects.requireNonNull(zip64Mode, "zip64Mode");
            return this;
        }
    }

    /**
     * Metadata and computed layout of one entry.
     */
    private static final class Entry {

        private final String name;
        private final byte[] encodedName;
        private final long size;
        private final long crc32;
        private final long dosTime;
        private final IOSupplier<SeekableByteChannel> content;
        private long localHeaderOffset;
        private int localHeaderLength;
        private boolean zip64Sizes;
        private boolean zip64Offset;
        private long centralHeaderOffset;
        private int centralHeaderLength;

        Entry(final String name, final byte[] encodedName, final long size, final long crc32, final long dosTime,
                final IOSupplier<SeekableByteChannel> content) {
            this.name = name;
            this.encodedName = encodedName;
            this.size = size;
            this.crc32 = crc32;
            this.dosTime = dosTime;
            this.content = content;
        }

        /**
         * Copies the metadata of an entry, without its layout.
         */
        Entry(final Entry other) {
            this(other.name, other.encodedName, other.size, other.crc32, other.dosTime, other.content);
        }

        long dataOffset() {
            return localHeaderOffset + localHeaderLength;
        }
    }

    private static final int DEFAULT_BUFFER_SIZE = 8192;

    /** General purpose flag: file names are encoded in UTF-8. */
    private static final int UTF8_FLAG = 1 << 11;

    private static final int LOCAL_HEADER_FIXED_LENGTH = 30;

    private static final int CENTRAL_HEADER_FIXED_LENGTH = 46;

    private static final int EOCD_LENGTH = 22;

    private static final int ZIP64_EOCD_LENGTH = 56;

    private static final int ZIP64_EOCD_LOCATOR_LENGTH = 20;

    private static final int EXTRA_FIELD_HEADER_LENGTH = 4;

    /**
     * Creates a new builder.
     *
     * @return a new builder.
     */
    public static Builder builder() {
        return new Builder();
    }

    private static void putLong8(final long value, final byte[] buf, final int offset) {
        System.arraycopy(ZipEightByteInteger.getBytes(value), 0, buf, offset, ZipConstants.DWORD);
    }

    private final Entry[] entries;
    private final long[] localHeaderOffsets;
    private final long[] centralHeaderOffsets;
    private final long centralDirectoryOffset;
    private final long centralDirectoryLength;
    private final byte[] trailer;
    private final long size;
    private final boolean verifyContent;
    private final int bufferSize;

    private StoredZipArchive(final Builder builder) throws Zip64RequiredException {
        // the layout is stored in the entries, so archives from the same builder must not share them
        this.entries = builder.entries.stream().map(Entry::new).toArray(Entry[]::new);
        this.verifyContent = builder.verifyContent;
        this.bufferSize = builder.bufferSize;
        final Zip64Mode mode = builder.zip64Mode;
        final boolean alwaysSizes = mode == Zip64Mode.Always || mode == Zip64Mode.AlwaysWithCompatibility;
        final boolean alwaysOffsets = mode == Zip64Mode.Always;
        localHeaderOffsets = new long[entries.length];
        centralHeaderOffsets = new long[entries.length];
        long position = 0;
        for (int i = 0; i < entries.length; i++) {
            final Entry entry = entries[i];
            entry.zip64Sizes = alwaysSizes || entry.size >= ZipConstants.ZIP64_MAGIC;
            entry.zip64Offset = alwaysOffsets || position >= ZipConstants.ZIP64_MAGIC;
            if (mode == Zip64Mode.Never) {
                if (entry.zip64Sizes) {
                    throw new Zip64RequiredException(entry.name + "'s size exceeds the limit of 4GByte.");
                }
                if (entry.zip64Offset) {
                    throw new Zip64RequiredException(Zip64RequiredException.ARCHIVE_TOO_BIG_MESSAGE);
                }
            }
            entry.localHeaderOffset = position;
            entry.localHeaderLength = LOCAL_HEADER_FIXED_LENGTH + entry.encodedName.length
                    + (entry.zip64Sizes ? EXTRA_FIELD_HEADER_LENGTH + 2 * ZipConstants.DWORD : 0);
            localHeaderOffsets[i] = position;
            position = Math.addExact(position, entry.localHeaderLength + entry.size);
        }
        centralDirectoryOffset = position;
        for (int i = 0; i < entries.length; i++) {
            final Entry entry = entries[i];
            final int extraLength = centralExtraLength(entry);
            entry.centralHeaderOffset = position;
            entry.centralHeaderLength = CENTRAL_HEADER_FIXED_LENGTH + entry.encodedName.length + extraLength;
            centralHeaderOffsets[i] = position;
            position = Math.addExact(position, entry.centralHeaderLength);
        }
        centralDirectoryLength = position - centralDirectoryOffset;
        final boolean zip64Eocd = alwaysSizes || entries.length >= ZipConstants.ZIP64_MAGIC_SHORT || centralDirectoryLength >= ZipConstants.ZIP64_MAGIC
                || centralDirectoryOffset >= ZipConstants.ZIP64_MAGIC;
        if (mode == Zip64Mode.Never && zip64Eocd) {
            if (entries.length >= ZipConstants.ZIP64_MAGIC_SHORT) {
                throw new Zip64RequiredException(Zip64RequiredException.TOO_MANY_ENTRIES_MESSAGE);
            }
            if (centralDirectoryLength >= ZipConstants.ZIP64_MAGIC) {
                throw new Zip64RequiredException(Zip64RequiredException.CENTRAL_DIRECTORY_SIZE_TOO_BIG_MESSAGE);
            }
            throw new Zip64RequiredException(Zip64RequiredException.ARCHIVE_TOO_BIG_MESSAGE);
        }
        trailer = createTrailer(position, zip64Eocd);
        size = position + trailer.length;
    }

    private int centralExtraLength(final Entry entry) {
        final int dataLength = (entry.zip64Sizes ? 2 * ZipConstants.DWORD : 0) + (entry.zip64Offset ? ZipConstants.DWORD : 0);
        return dataLength == 0 ? 0 : EXTRA_FIELD_HEADER_LENGTH + dataLength;
    }

    private void copyContent(final Entry entry, final long contentOffset, final long length, final OutputStream out) throws IOException {
        final boolean complete = contentOffset == 0 && length == entry.size;
        final CRC32 crc = verifyContent && complete ? new CRC32() : null;
        try (SeekableByteChannel channel = Objects.requireNonNull(entry.content.get(), "channel")) {
            if (verifyContent && channel.size() != entry.size) {
                throw new ZipException("Content size of entry '" + entry.name + "' is " + channel.size() + ", expected " + entry.size);
            }
            channel.position(contentOffset);
            final ByteBuffer buffer = ByteBuffer.allocate((int) Math.min(bufferSize, length));
            long remaining = length;
            while (remaining > 0) {
                buffer.clear();
                buffer.limit((int) Math.min(buffer.capacity(), remaining));
                final int read = channel.read(buffer);
                if (read < 0) {
                    throw new EOFException("Unexpected end of content of entry '" + entry.name + "', " + remaining + " bytes missing");
                }
                out.write(buffer.array(), 0, read);
                if (crc != null) {
                    crc.update(buffer.array(), 0, read);
                }
                remaining -= read;
            }
        }
        if (crc != null && crc.getValue() != entry.crc32) {
            throw new ZipException(String.format("CRC-32 of entry '%s' is %08x, expected %08x", entry.name, crc.getValue(), entry.crc32));
        }
    }

    private byte[] createCentralHeader(final Entry entry) {
        final int nameLength = entry.encodedName.length;
        final int extraLength = entry.centralHeaderLength - CENTRAL_HEADER_FIXED_LENGTH - nameLength;
        final boolean zip64 = extraLength > 0;
        final byte[] buf = new byte[entry.centralHeaderLength];
        ZipLong.CFH_SIG.putLong(buf, 0);
        ZipShort.putShort(zip64 ? ZipConstants.ZIP64_MIN_VERSION : ZipConstants.DATA_DESCRIPTOR_MIN_VERSION, buf, 4);
        ZipShort.putShort(zip64 ? ZipConstants.ZIP64_MIN_VERSION : ZipConstants.INITIAL_VERSION, buf, 6);
        ZipShort.putShort(UTF8_FLAG, buf, 8);
        ZipShort.putShort(ZipMethod.STORED.getCode(), buf, 10);
        ZipLong.putLong(entry.dosTime, buf, 12);
        ZipLong.putLong(entry.crc32, buf, 16);
        final long size32 = entry.zip64Sizes ? ZipConstants.ZIP64_MAGIC : entry.size;
        ZipLong.putLong(size32, buf, 20);
        ZipLong.putLong(size32, buf, 24);
        ZipShort.putShort(nameLength, buf, 28);
        ZipShort.putShort(extraLength, buf, 30);
        // comment length, disk number start, internal and external attributes are zero
        ZipLong.putLong(entry.zip64Offset ? ZipConstants.ZIP64_MAGIC : entry.localHeaderOffset, buf, 42);
        System.arraycopy(entry.encodedName, 0, buf, CENTRAL_HEADER_FIXED_LENGTH, nameLength);
        if (zip64) {
            int offset = CENTRAL_HEADER_FIXED_LENGTH + nameLength;
            ZipShort.putShort(Zip64ExtendedInformationExtraField.HEADER_ID.getValue(), buf, offset);
            ZipShort.putShort(extraLength - EXTRA_FIELD_HEADER_LENGTH, buf, offset + 2);
            offset += EXTRA_FIELD_HEADER_LENGTH;
            if (entry.zip64Sizes) {
                putLong8(entry.size, buf, offset);
                putLong8(entry.size, buf, offset + ZipConstants.DWORD);
                offset += 2 * ZipConstants.DWORD;
            }
            if (entry.zip64Offset) {
                putLong8(entry.localHeaderOffset, buf, offset);
            }
        }
        return buf;
    }

    private byte[] createLocalHeader(final Entry entry) {
        final int nameLength = entry.encodedName.length;
        final byte[] buf = new byte[entry.localHeaderLength];
        ZipLong.LFH_SIG.putLong(buf, 0);
        ZipShort.putShort(entry.zip64Sizes ? ZipConstants.ZIP64_MIN_VERSION : ZipConstants.INITIAL_VERSION, buf, 4);
        ZipShort.putShort(UTF8_FLAG, buf, 6);
        ZipShort.putShort(ZipMethod.STORED.getCode(), buf, 8);
        ZipLong.putLong(entry.dosTime, buf, 10);
        ZipLong.putLong(entry.crc32, buf, 14);
        final long size32 = entry.zip64Sizes ? ZipConstants.ZIP64_MAGIC : entry.size;
        ZipLong.putLong(size32, buf, 18);
        ZipLong.putLong(size32, buf, 22);
        ZipShort.putShort(nameLength, buf, 26);
        ZipShort.putShort(entry.localHeaderLength - LOCAL_HEADER_FIXED_LENGTH - nameLength, buf, 28);
        System.arraycopy(entry.encodedName, 0, buf, LOCAL_HEADER_FIXED_LENGTH, nameLength);
        if (entry.zip64Sizes) {
            final int offset = LOCAL_HEADER_FIXED_LENGTH + nameLength;
            ZipShort.putShort(Zip64ExtendedInformationExtraField.HEADER_ID.getValue(), buf, offset);
            ZipShort.putShort(2 * ZipConstants.DWORD, buf, offset + 2);
            putLong8(entry.size, buf, offset + EXTRA_FIELD_HEADER_LENGTH);
            putLong8(entry.size, buf, offset + EXTRA_FIELD_HEADER_LENGTH + ZipConstants.DWORD);
        }
        return buf;
    }

    private byte[] createTrailer(final long zip64EocdOffset, final boolean zip64Eocd) {
        final byte[] buf = new byte[(zip64Eocd ? ZIP64_EOCD_LENGTH + ZIP64_EOCD_LOCATOR_LENGTH : 0) + EOCD_LENGTH];
        int offset = 0;
        if (zip64Eocd) {
            // Zip64 end of central directory record
            System.arraycopy(ZipArchiveOutputStream.ZIP64_EOCD_SIG, 0, buf, offset, ZipConstants.WORD);
            putLong8(ZIP64_EOCD_LENGTH - ZipConstants.WORD - ZipConstants.DWORD, buf, offset + 4);
            ZipShort.putShort(ZipConstants.ZIP64_MIN_VERSION, buf, offset + 12);
            ZipShort.putShort(ZipConstants.ZIP64_MIN_VERSION, buf, offset + 14);
            // number of this disk and of the disk with the central directory are zero
            putLong8(entries.length, buf, offset + 24);
            putLong8(entries.length, buf, offset + 32);
            putLong8(centralDirectoryLength, buf, offset + 40);
            putLong8(centralDirectoryOffset, buf, offset + 48);
            offset += ZIP64_EOCD_LENGTH;
            // Zip64 end of central directory locator
            System.arraycopy(ZipArchiveOutputStream.ZIP64_EOCD_LOC_SIG, 0, buf, offset, ZipConstants.WORD);
            putLong8(zip64EocdOffset, buf, offset + 8);
            ZipLong.putLong(1, buf, offset + 16);
            offset += ZIP64_EOCD_LOCATOR_LENGTH;
        }
        // end of central directory record
        System.arraycopy(ZipArchiveOutputStream.EOCD_SIG, 0, buf, offset, ZipConstants.WORD);
        final int entryCount = Math.min(entries.length, ZipConstants.ZIP64_MAGIC_SHORT);
        ZipShort.putShort(entryCount, buf, offset + 8);
        ZipShort.putShort(entryCount, buf, offset + 10);
        ZipLong.putLong(Math.min(centralDirectoryLength, ZipConstants.ZIP64_MAGIC), buf, offset + 12);
        ZipLong.putLong(Math.min(centralDirectoryOffset, ZipConstants.ZIP64_MAGIC), buf, offset + 16);
        // comment length is zero
        return buf;
    }

    /**
     * Gets the number of entries.
     *
     * @return the number of entries.
     */
    public int getEntryCount() {
        return entries.length;
    }

    /**
     * Gets the total size of the archive in bytes.
     *
     * @return the size of the archive.
     */
    public long getSize() {
        return size;
    }

    /**
     * Finds the last index whose offset is less than or equal to the given position.
     */
    private static int indexOf(final long[] offsets, final long position) {
        final int index = Arrays.binarySearch(offsets, position);
        return index >= 0 ? index : Math.max(-index - 2, 0);
    }

    /**
     * Writes the complete archive.
     *
     * @param out the output stream, not closed by this method.
     * @throws IOException if entry content can't be read, doesn't match its size or CRC-32, or the output stream fails.
     */
    public void writeTo(final OutputStream out) throws IOException {
        writeTo(out, 0, size);
    }

    /**
     * Writes a range of the archive.
     *
     * @param out    the output stream, not closed by this method.
     * @param offset the offset of the first byte to write, from the start of the archive.
     * @param length the number of bytes to write.
     * @throws IOException               if entry content can't be read, doesn't match its size or CRC-32, or the output stream fails.
     * @throws IndexOutOfBoundsException if the range is not inside the archive.
     */
    public void writeTo(final OutputStream out, final long offset, final long length) throws IOException {
        Objects.requireNonNull(out, "out");
        if (offset < 0 || length < 0 || offset > size - length) {
            throw new IndexOutOfBoundsException("Range " + offset + "+" + length + " is outside of the archive of size " + size);
        }
        final long end = offset + length;
        long position = offset;
        if (position < centralDirectoryOffset && position < end) {
            for (int i = indexOf(localHeaderOffsets, position); i < entries.length && position < end; i++) {
                final Entry entry = entries[i];
                final long dataOffset = entry.dataOffset();
                if (position < dataOffset) {
                    final int from = (int) (position - entry.localHeaderOffset);
                    final int to = (int) (Math.min(dataOffset, end) - entry.localHeaderOffset);
                    out.write(createLocalHeader(entry), from, to - from);
                    position = entry.localHeaderOffset + to;
                }
                final long dataEnd = dataOffset + entry.size;
                if (position < end && position < dataEnd) {
                    final long count = Math.min(dataEnd, end) - position;
                    copyContent(entry, position - dataOffset, count, out);
                    position += count;
                }
            }
        }
        final long trailerOffset = centralDirectoryOffset + centralDirectoryLength;
        if (position < trailerOffset && position < end) {
            for (int i = indexOf(centralHeaderOffsets, position); i < entries.length && position < end; i++) {
                final Entry entry = entries[i];
                final int from = (int) (position - entry.centralHeaderOffset);
                final int to = (int) (Math.min(entry.centralHeaderOffset + entry.centralHeaderLength, end) - entry.centralHeaderOffset);
                out.write(createCentralHeader(entry), from, to - from);
                position = entry.centralHeaderOffset + to;
            }
        }
        if (position < end) {
            final int from = (int) (position - trailerOffset);
            out.write(trailer, from, (int) (end - position));
        }
    }
}
