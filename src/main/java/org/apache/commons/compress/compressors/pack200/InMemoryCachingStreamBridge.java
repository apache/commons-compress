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

package org.apache.commons.compress.compressors.pack200;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;

import org.apache.commons.compress.MemoryLimitException;
import org.apache.commons.io.IOUtils;

/**
 * StreamBridge that caches all data written to the output side in memory.
 *
 * @since 1.3
 */
final class InMemoryCachingStreamBridge extends AbstractStreamBridge {

    /**
     * Provides an input view without copying the cached bytes.
     *
     * <p>
     * The JDK {@link ByteArrayOutputStream} exposes its backing array and byte count to subclasses, allowing a {@link ByteArrayInputStream} view that
     * preserves mark/reset support without copying the cached bytes. Commons IO's
     * {@link org.apache.commons.io.output.UnsynchronizedByteArrayOutputStream#toInputStream()} returns a {@link java.io.SequenceInputStream} for nonempty data.
     * That view does not support mark/reset. Using {@code toByteArray()} to create an input stream with mark/reset support would copy the entire cache.
     * </p>
     *
     * <p>
     * The enclosing bridge already synchronizes cache writes and creation of input views; the JDK stream is used for direct access to its backing array.
     * </p>
     */
    private static final class Cache extends ByteArrayOutputStream {

        /**
         * Creates an input view of the current contents, excluding any subsequent writes.
         *
         * @return An input stream with mark and reset support.
         */
        InputStream toInputStream() {
            return new ByteArrayInputStream(buf, 0, count);
        }
    }

    private final Cache cache;

    private final int memoryLimitKiB;

    /**
     * Constructs an in-memory cache with the given size limit.
     *
     * @param memoryLimitKiB The maximum number of cached kibibytes, or a negative value for no limit.
     */
    InMemoryCachingStreamBridge(final int memoryLimitKiB) {
        super(new Cache());
        cache = (Cache) out;
        this.memoryLimitKiB = memoryLimitKiB;
    }

    /**
     * Checks the cache size before writing any bytes.
     *
     * @param additional The number of bytes to append.
     * @throws MemoryLimitException if the resulting cache size would exceed the limit.
     */
    private void checkCacheLimit(final int additional) throws MemoryLimitException {
        final long memoryNeededKiB = ((long) cache.size() + additional + 1023) / 1024;
        if (memoryLimitKiB >= 0 && memoryNeededKiB > memoryLimitKiB) {
            throw new MemoryLimitException(memoryNeededKiB, memoryLimitKiB);
        }
    }

    @Override
    synchronized InputStream createInputStream() throws IOException {
        return cache.toInputStream();
    }

    @Override
    public synchronized void write(final byte[] b, final int off, final int len) throws IOException {
        IOUtils.checkFromIndexSize(b, off, len);
        checkCacheLimit(len);
        cache.write(b, off, len);
    }

    @Override
    public synchronized void write(final int b) throws IOException {
        checkCacheLimit(1);
        cache.write(b);
    }
}
