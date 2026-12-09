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

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.Map;
import java.util.Objects;
import java.util.jar.JarOutputStream;

import org.apache.commons.compress.MemoryLimitException;
import org.apache.commons.compress.compressors.AbstractCompressorBuilder;
import org.apache.commons.compress.compressors.CompressorInputStream;
import org.apache.commons.compress.compressors.CompressorStreamFactory;
import org.apache.commons.compress.java.util.jar.Pack200;
import org.apache.commons.io.IOUtils;
import org.apache.commons.io.build.AbstractOrigin;
import org.apache.commons.io.build.AbstractOrigin.FileOrigin;

/**
 * An input stream that decompresses from the Pack200 format to be read as any other stream.
 *
 * <p>
 * The {@link CompressorInputStream#getCount getCount} and {@link CompressorInputStream#getBytesRead getBytesRead} methods always return 0.
 * </p>
 *
 * <p>
 * To build an instance, use {@link Builder}. Since 1.29.0, builders and constructors use {@link CompressorStreamFactory#DEFAULT_MEMORY_LIMIT_KIB} to limit
 * the generated JAR bytes cached in memory. Use the builder to configure a different limit. {@link Pack200Strategy#TEMP_FILE} is unaffected.
 * </p>
 *
 * @NotThreadSafe
 * @since 1.3
 */
public class Pack200CompressorInputStream extends CompressorInputStream {

    // @formatter:off
    /**
     * Builds a new {@link Pack200CompressorInputStream}.
     *
     * <p>
     * The {@linkplain #setMemoryLimitKiB(int) memory limit} applies only to {@link Pack200Strategy#IN_MEMORY}; {@link Pack200Strategy#TEMP_FILE} is unaffected.
     * The default is {@link CompressorStreamFactory#DEFAULT_MEMORY_LIMIT_KIB} (1 GiB). Any negative value means no limit, and zero permits no cached bytes.
     * </p>
     *
     * <p>
     * The limit counts generated JAR bytes cached, including JAR headers and possibly compressed entries. It does not limit the unpacker's working memory,
     * unused buffer capacity, or temporary allocations while the cache grows. Unpacking still completes during construction.
     * </p>
     *
     * <p>
     * If a write would exceed the limit, construction fails with {@link MemoryLimitException} and closes the source stream.
     * </p>
     *
     * <p>
     * For example:
     * </p>
     * <pre>{@code
     * Pack200CompressorInputStream s = Pack200CompressorInputStream.builder()
     *   .setPath(path)
     *   .setStrategy(Pack200Strategy.TEMP_FILE)
     *   .get();}
     * </pre>
     *
     * @since 1.29.0
     * @see #get()
     */
    // @formatter:on
    public static class Builder extends AbstractCompressorBuilder<Pack200CompressorInputStream, Builder> {

        private Map<String, String> properties;

        private Pack200Strategy strategy = Pack200Strategy.IN_MEMORY;

        /**
         * Constructs a new builder of {@link Pack200CompressorInputStream}.
         */
        public Builder() {
            super.setMemoryLimitKiB(CompressorStreamFactory.DEFAULT_MEMORY_LIMIT_KIB);
        }

        /**
         * Builds a new {@link Pack200CompressorInputStream}.
         *
         * <p>
         * You must set input that supports {@link InputStream}, otherwise, this method throws an exception.
         * </p>
         *
         * @return A new instance.
         * @throws IOException                   if reading or caching fails.
         * @throws MemoryLimitException          if the in-memory cache would exceed the configured limit.
         * @throws IllegalStateException         if the {@code origin} is {@code null}.
         * @throws UnsupportedOperationException if the origin cannot be converted to an {@link InputStream}.
         * @see AbstractOrigin#getInputStream(java.nio.file.OpenOption...)
         */
        @Override
        public Pack200CompressorInputStream get() throws IOException {
            return new Pack200CompressorInputStream(this);
        }

        /**
         * Gets the file to unpack directly, or {@code null} to use an input stream.
         *
         * @return The file origin when no custom open options are set, otherwise {@code null}.
         */
        private File getUnpackFile() {
            return checkOrigin() instanceof FileOrigin && getOpenOptions().length == 0 ? getFile() : null;
        }

        /**
         * Sets the Pack200 unpacker properties.
         *
         * @param properties Pack200 properties to use, or {@code null} to use the unpacker's defaults.
         * @return {@code this} instance.
         */
        public Builder setProperties(final Map<String, String> properties) {
            this.properties = properties;
            return this;
        }

        /**
         * Sets the strategy used to cache the unpacked JAR.
         *
         * <p>
         * The default is {@link Pack200Strategy#IN_MEMORY}.
         * </p>
         *
         * @param strategy The caching strategy, not {@code null}.
         * @return {@code this} instance.
         * @throws NullPointerException if {@code strategy} is {@code null}.
         */
        public Builder setStrategy(final Pack200Strategy strategy) {
            this.strategy = Objects.requireNonNull(strategy, "strategy");
            return this;
        }
    }

    private static final byte[] CAFE_DOOD = { (byte) 0xCA, (byte) 0xFE, (byte) 0xD0, (byte) 0x0D };
    private static final int SIG_LENGTH = CAFE_DOOD.length;

    /**
     * Constructs a new builder of {@link Pack200CompressorInputStream}.
     *
     * @return A new builder of {@link Pack200CompressorInputStream}.
     * @since 1.29.0
     */
    public static Builder builder() {
        return new Builder();
    }

    /**
     * Checks if the signature matches what is expected for a pack200 file (0xCAFED00D).
     *
     * @param signature The bytes to check.
     * @param length    The number of bytes to check.
     * @return true, if this stream is a pack200 compressed stream, false otherwise.
     */
    public static boolean matches(final byte[] signature, final int length) {
        if (length < SIG_LENGTH) {
            return false;
        }

        for (int i = 0; i < SIG_LENGTH; i++) {
            if (signature[i] != CAFE_DOOD[i]) {
                return false;
            }
        }

        return true;
    }

    private final InputStream originalInputStream;

    private final AbstractStreamBridge abstractStreamBridge;

    /**
     * Constructs a new instance configured by the given builder.
     *
     * @param builder The builder.
     * @throws IOException if reading or caching fails.
     */
    private Pack200CompressorInputStream(final Builder builder) throws IOException {
        final File file = builder.getUnpackFile();
        originalInputStream = file == null ? builder.getInputStream() : null;
        abstractStreamBridge = builder.strategy.newStreamBridge(builder.getMemoryLimitKiB());
        try (JarOutputStream jarOut = new JarOutputStream(abstractStreamBridge)) {
            final Pack200.Unpacker unpacker = Pack200.newUnpacker();
            if (builder.properties != null) {
                unpacker.properties().putAll(builder.properties);
            }
            if (file == null) {
                unpacker.unpack(originalInputStream, jarOut);
            } else {
                unpacker.unpack(file, jarOut);
            }
        } catch (final MemoryLimitException e) {
            IOUtils.closeQuietly(originalInputStream);
            throw e;
        }
    }

    /**
     * Decompresses the given file, caching the decompressed data in memory.
     *
     * @param file The file to decompress.
     * @throws IOException if reading fails.
     */
    public Pack200CompressorInputStream(final File file) throws IOException {
        this(builder().setFile(file));
    }

    /**
     * Decompresses the given file, caching the decompressed data in memory and using the given properties.
     *
     * @param file       The file to decompress.
     * @param properties Pack200 properties to use.
     * @throws IOException if reading fails.
     * @deprecated Use {@link #builder()}.
     */
    @Deprecated
    public Pack200CompressorInputStream(final File file, final Map<String, String> properties) throws IOException {
        this(builder().setFile(file).setProperties(properties));
    }

    /**
     * Decompresses the given file using the given strategy to cache the results.
     *
     * @param file The file to decompress.
     * @param mode The strategy to use.
     * @throws IOException if reading fails.
     * @deprecated Use {@link #builder()}.
     */
    @Deprecated
    public Pack200CompressorInputStream(final File file, final Pack200Strategy mode) throws IOException {
        this(builder().setFile(file).setStrategy(mode));
    }

    /**
     * Decompresses the given file using the given strategy to cache the results and the given properties.
     *
     * @param file       The file to decompress.
     * @param mode       The strategy to use.
     * @param properties Pack200 properties to use.
     * @throws IOException if reading fails.
     * @deprecated Use {@link #builder()}.
     */
    @Deprecated
    public Pack200CompressorInputStream(final File file, final Pack200Strategy mode, final Map<String, String> properties) throws IOException {
        this(builder().setFile(file).setStrategy(mode).setProperties(properties));
    }

    /**
     * Decompresses the given stream, caching the decompressed data in memory.
     *
     * <p>
     * When reading from a file the File-arg constructor may provide better performance.
     * </p>
     *
     * @param inputStream The InputStream from which this object should be created.
     * @throws IOException if reading fails.
     */
    public Pack200CompressorInputStream(final InputStream inputStream) throws IOException {
        this(builder().setInputStream(inputStream));
    }

    /**
     * Decompresses the given stream, caching the decompressed data in memory and using the given properties.
     *
     * <p>
     * When reading from a file the File-arg constructor may provide better performance.
     * </p>
     *
     * @param inputStream The InputStream from which this object should be created.
     * @param properties  Pack200 properties to use.
     * @throws IOException if reading fails.
     * @deprecated Use {@link #builder()}.
     */
    @Deprecated
    public Pack200CompressorInputStream(final InputStream inputStream, final Map<String, String> properties) throws IOException {
        this(builder().setInputStream(inputStream).setProperties(properties));
    }

    /**
     * Decompresses the given stream using the given strategy to cache the results.
     *
     * <p>
     * When reading from a file the File-arg constructor may provide better performance.
     * </p>
     *
     * @param inputStream The InputStream from which this object should be created.
     * @param mode        The strategy to use.
     * @throws IOException if reading fails.
     * @deprecated Use {@link #builder()}.
     */
    @Deprecated
    public Pack200CompressorInputStream(final InputStream inputStream, final Pack200Strategy mode) throws IOException {
        this(builder().setInputStream(inputStream).setStrategy(mode));
    }

    /**
     * Decompresses the given stream using the given strategy to cache the results and the given properties.
     *
     * <p>
     * When reading from a file the File-arg constructor may provide better performance.
     * </p>
     *
     * @param inputStream The InputStream from which this object should be created.
     * @param mode        The strategy to use.
     * @param properties  Pack200 properties to use.
     * @throws IOException if reading fails.
     * @deprecated Use {@link #builder()}.
     */
    @Deprecated
    public Pack200CompressorInputStream(final InputStream inputStream, final Pack200Strategy mode, final Map<String, String> properties) throws IOException {
        this(builder().setInputStream(inputStream).setStrategy(mode).setProperties(properties));
    }

    @SuppressWarnings("resource") // Does not allocate
    @Override
    public int available() throws IOException {
        return getInputStream().available();
    }

    @Override
    public void close() throws IOException {
        try {
            abstractStreamBridge.stop();
        } finally {
            IOUtils.close(originalInputStream);
        }
    }

    private InputStream getInputStream() throws IOException {
        return abstractStreamBridge.getInputStream();
    }

    @SuppressWarnings("resource") // Does not allocate
    @Override
    public synchronized void mark(final int limit) {
        try {
            getInputStream().mark(limit);
        } catch (final IOException ex) {
            throw new UncheckedIOException(ex); // NOSONAR
        }
    }

    @SuppressWarnings("resource") // Does not allocate
    @Override
    public boolean markSupported() {
        try {
            return getInputStream().markSupported();
        } catch (final IOException ex) { // NOSONAR
            return false;
        }
    }

    @SuppressWarnings("resource") // Does not allocate
    @Override
    public int read() throws IOException {
        return getInputStream().read();
    }

    @SuppressWarnings("resource") // Does not allocate
    @Override
    public int read(final byte[] b) throws IOException {
        return getInputStream().read(b);
    }

    @SuppressWarnings("resource") // Does not allocate
    @Override
    public int read(final byte[] b, final int off, final int count) throws IOException {
        return getInputStream().read(b, off, count);
    }

    @SuppressWarnings("resource") // Does not allocate
    @Override
    public synchronized void reset() throws IOException {
        getInputStream().reset();
    }

    @SuppressWarnings("resource") // Does not allocate
    @Override
    public long skip(final long count) throws IOException {
        return IOUtils.skip(getInputStream(), count);
    }
}
