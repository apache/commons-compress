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
package org.apache.commons.compress.archivers.sevenz;

import static org.apache.commons.lang3.reflect.FieldUtils.readDeclaredField;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.Channel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

import org.apache.commons.compress.AbstractTest;
import org.apache.commons.compress.archivers.ArchiveException;
import org.apache.commons.io.channels.ByteArraySeekableByteChannel;
import org.apache.commons.io.channels.FilterSeekableByteChannel;
import org.apache.commons.io.output.UnsynchronizedByteArrayOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Tests archive ownership, header and entry key reuse, and cleanup on success and failure.
 */
class SevenZKeyCacheTest extends AbstractTest {

    /**
     * Gets the cache of an open archive.
     *
     * @param file the archive.
     * @return the archive's cache.
     * @throws IllegalAccessException if the test cannot access the field.
     */
    private static AES256SHA256KeyCache cache(final SevenZFile file) throws IllegalAccessException {
        return (AES256SHA256KeyCache) readDeclaredField(file, "keyCache", true);
    }

    /**
     * Gets the cache's owned arrays for testing their lifecycle.
     *
     * @param cache the cache.
     * @return the map retaining the derived keys.
     * @throws IllegalAccessException if the test cannot access the field.
     */
    private static Map<?, ?> keys(final AES256SHA256KeyCache cache) throws IllegalAccessException {
        return (Map<?, ?>) readDeclaredField(cache, "keys", true);
    }

    /**
     * Supplies failures that can occur after header key derivation.
     *
     * @return the failures to inject.
     */
    static Stream<Throwable> constructionFailures() {
        return Stream.of(new IOException("read"), new ArithmeticException("read"), new IllegalArgumentException("read"),
                new IllegalStateException("read"), new AssertionError("read"));
    }

    /**
     * Supplies channel-opening failures that must retain their original exception types.
     *
     * @return the failures to inject.
     */
    static Stream<RuntimeException> channelAcquisitionFailures() {
        return Stream.of(new IllegalArgumentException("open"), new ArithmeticException("open"));
    }

    /**
     * Reads the current entry completely, including checksum verification.
     *
     * @param file the archive positioned at the entry.
     * @return the entry contents.
     * @throws IOException if reading or checksum verification fails.
     */
    private static byte[] readEntry(final SevenZFile file) throws IOException {
        final UnsynchronizedByteArrayOutputStream out = UnsynchronizedByteArrayOutputStream.builder().get();
        final byte[] buffer = new byte[128];
        int count;
        while ((count = file.read(buffer)) != -1) {
            out.write(buffer, 0, count);
        }
        return out.toByteArray();
    }

    @Test
    void testBuilderReuseKeepsArchivesIndependent() throws Exception {
        final SevenZFile.Builder builder = SevenZFile.builder().setPath(getPath("bla.encrypted.7z")).setPassword("foo");
        final byte[] builderPassword = (byte[]) readDeclaredField(builder, "password", true);
        final byte[] expectedPassword = builderPassword.clone();
        try (SevenZFile first = builder.get(); SevenZFile second = builder.get()) {
            final AES256SHA256KeyCache firstCache = cache(first);
            final AES256SHA256KeyCache secondCache = cache(second);
            assertNotSame(firstCache, secondCache);
            final byte[] firstKey = (byte[]) keys(firstCache).values().iterator().next();
            final byte[] secondKey = (byte[]) keys(secondCache).values().iterator().next();
            assertNotSame(firstKey, secondKey);
            assertArrayEquals(firstKey, secondKey);
            first.close();
            assertArrayEquals(new byte[firstKey.length], firstKey);
            assertFalse(Arrays.equals(new byte[secondKey.length], secondKey));
            assertNotNull(second.getNextEntry());
            assertTrue(readEntry(second).length > 0);
        }
        assertArrayEquals(expectedPassword, builderPassword);
    }

    @ParameterizedTest
    @MethodSource("channelAcquisitionFailures")
    void testChannelAcquisitionFailureClosesCache(final RuntimeException failure) throws IOException {
        final AES256SHA256KeyCache cache = new AES256SHA256KeyCache();
        final SevenZFile.Builder builder = new SevenZFile.Builder() {
            @Override
            public <C extends Channel> C getChannel(final Class<C> channelType) {
                throw failure;
            }
        };
        assertSame(failure, assertThrows(failure.getClass(), () -> new SevenZFile(builder, cache).close()));
        assertThrows(ArchiveException.class, () -> cache.getKey(19, new byte[0], () -> fail("Failed opening must close its cache")));
    }

    @Test
    void testInvalidOpenOptionsPreserveExceptionType() throws IOException {
        final Path path = writeArchive("invalid-options.7z", "foo", 1);
        assertThrows(IllegalArgumentException.class, () -> SevenZFile.builder().setPath(path)
                .setOpenOptions(StandardOpenOption.READ, StandardOpenOption.APPEND).get().close());
    }

    @Test
    void testCloseFailureStillClearsPasswordAndKeys() throws Exception {
        final IOException closeFailure = new IOException("close");
        final ByteArraySeekableByteChannel delegate = ByteArraySeekableByteChannel.wrap(readAllBytes("bla.encrypted.7z"));
        final FilterSeekableByteChannel<ByteArraySeekableByteChannel> channel = new FilterSeekableByteChannel<ByteArraySeekableByteChannel>(delegate) {
            @Override
            public void close() throws IOException {
                super.close();
                throw closeFailure;
            }
        };
        final SevenZFile file = SevenZFile.builder().setChannel(channel).setPassword("foo").get();
        final AES256SHA256KeyCache cache = cache(file);
        final byte[] password = (byte[]) readDeclaredField(file, "password", true);
        final byte[] key = (byte[]) keys(cache).values().iterator().next();
        assertSame(closeFailure, assertThrows(IOException.class, file::close));
        file.close();
        assertFalse(delegate.isOpen());
        assertNull(readDeclaredField(file, "password", true));
        assertArrayEquals(new byte[password.length], password);
        assertArrayEquals(new byte[key.length], key);
        assertTrue(keys(cache).isEmpty());
        assertThrows(ArchiveException.class, () -> cache.getKey(19, new byte[0], () -> fail("Closed cache must not derive")));
    }

    @ParameterizedTest
    @MethodSource("constructionFailures")
    void testConstructionFailureClearsDerivedKeys(final Throwable failure) throws Exception {
        final AES256SHA256KeyCache cache = new AES256SHA256KeyCache();
        final Map<?, ?> keys = keys(cache);
        final AtomicReference<byte[]> retained = new AtomicReference<>();
        final IOException closeFailure = new IOException("close");
        final ByteArraySeekableByteChannel delegate = ByteArraySeekableByteChannel.wrap(readAllBytes("bla.encrypted.7z"));
        final FilterSeekableByteChannel<ByteArraySeekableByteChannel> channel = new FilterSeekableByteChannel<ByteArraySeekableByteChannel>(delegate) {
            @Override
            public void close() throws IOException {
                super.close();
                throw closeFailure;
            }

            @Override
            public int read(final ByteBuffer dst) throws IOException {
                if (!keys.isEmpty()) {
                    retained.set((byte[]) keys.values().iterator().next());
                    if (failure instanceof IOException) {
                        throw (IOException) failure;
                    }
                    if (failure instanceof RuntimeException) {
                        throw (RuntimeException) failure;
                    }
                    throw (Error) failure;
                }
                return super.read(dst);
            }
        };
        final SevenZFile.Builder builder = SevenZFile.builder().setChannel(channel).setPassword("foo");
        final byte[] builderPassword = ((byte[]) readDeclaredField(builder, "password", true)).clone();
        final Class<? extends Throwable> expected = failure instanceof ArithmeticException || failure instanceof IllegalArgumentException
                ? ArchiveException.class : failure.getClass();
        final Throwable thrown = assertThrows(expected, () -> new SevenZFile(builder, cache) {
            @Override
            public void close() {
                fail("Constructor cleanup must not call an override on a partially constructed archive");
            }
        }.close());
        if (expected == ArchiveException.class) {
            assertSame(failure, thrown.getCause());
        } else {
            assertSame(failure, thrown);
        }
        assertEquals(1, thrown.getSuppressed().length);
        assertSame(closeFailure, thrown.getSuppressed()[0]);
        assertNotNull(retained.get(), "Failure must occur after key derivation");
        assertArrayEquals(new byte[retained.get().length], retained.get());
        assertTrue(keys.isEmpty());
        assertFalse(delegate.isOpen());
        assertArrayEquals(builderPassword, (byte[]) readDeclaredField(builder, "password", true));
        assertThrows(ArchiveException.class, () -> cache.getKey(19, new byte[0], () -> fail("Failed archive must close its cache")));
    }

    @Test
    void testEncryptedHeaderAndEntriesShareKey() throws Exception {
        final SevenZFile.Builder builder = SevenZFile.builder().setPath(getPath("bla.encrypted.7z")).setPassword("foo");
        final AES256SHA256KeyCache cache = new AES256SHA256KeyCache();
        final byte[] key;
        try (SevenZFile file = new SevenZFile(builder, cache)) {
            final Map<?, ?> keys = keys(cache);
            assertEquals(1, keys.size());
            key = (byte[]) keys.values().iterator().next();
            while (file.getNextEntry() != null) {
                readEntry(file);
                assertEquals(1, keys.size());
                assertSame(key, keys.values().iterator().next(), "Matching entry inputs must reuse the header's derived key");
            }
        }
        assertArrayEquals(new byte[key.length], key);
        assertTrue(keys(cache).isEmpty());
    }

    @Test
    void testFiftyFoldersShareKey() throws Exception {
        final Path path = writeArchive("cached-keys.7z", "foo", 50);
        final byte[] data = {1, 2, 3};
        try (SevenZFile file = SevenZFile.builder().setPath(path).setPassword("foo").get()) {
            final Map<?, ?> keys = keys(cache(file));
            assertTrue(keys.isEmpty());
            byte[] key = null;
            for (int i = 0; i < 50; i++) {
                assertNotNull(file.getNextEntry());
                assertArrayEquals(data, readEntry(file));
                assertEquals(1, keys.size());
                final byte[] current = (byte[]) keys.values().iterator().next();
                if (key == null) {
                    key = current;
                } else {
                    assertSame(key, current);
                }
            }
            assertNull(file.getNextEntry());
        }
    }

    @Test
    void testIndependentArchivesReadConcurrently() throws Exception {
        final ExecutorService executor = Executors.newFixedThreadPool(4);
        try {
            final List<Callable<byte[]>> readers = new ArrayList<>();
            for (int i = 0; i < 4; i++) {
                final String password = "password-" + i;
                final Path path = writeArchive("concurrent-" + i + ".7z", password, 1);
                readers.add(() -> {
                    try (SevenZFile file = SevenZFile.builder().setPath(path).setPassword(password).get()) {
                        assertNotNull(file.getNextEntry());
                        return readEntry(file);
                    }
                });
            }
            final List<Future<byte[]>> results = executor.invokeAll(readers, 10, TimeUnit.SECONDS);
            for (final Future<byte[]> result : results) {
                assertArrayEquals(new byte[] {1, 2, 3}, result.get());
            }
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void testClosedArchiveCannotPopulateCache() throws Exception {
        final Path path = writeArchive("closed.7z", "foo", 1);
        try (SevenZFile file = SevenZFile.builder().setPath(path).setPassword("foo").get()) {
            final Map<?, ?> keys = keys(cache(file));
            final SevenZArchiveEntry entry = file.getNextEntry();
            try (InputStream in = file.getInputStream(entry)) {
                assertTrue(keys.isEmpty());
                file.close();
                assertThrows(IOException.class, in::read);
                assertTrue(keys.isEmpty());
            }
        }
    }

    @Test
    void testWrongPasswordCannotReuseAnotherArchivesKey() throws Exception {
        final SevenZFile.Builder builder = SevenZFile.builder().setPath(getPath("bla.encrypted.7z")).setPassword("foo");
        try (SevenZFile file = builder.get()) {
            assertNotNull(file.getNextEntry());
            assertTrue(readEntry(file).length > 0);
        }
        builder.setPassword("wrong");
        assertThrows(IOException.class, () -> builder.get().close());
        builder.setPassword("foo");
        try (SevenZFile file = builder.get()) {
            assertNotNull(file.getNextEntry());
            assertTrue(readEntry(file).length > 0);
        }
    }

    /**
     * Writes independently encrypted folders sharing derivation inputs.
     *
     * @param name the archive file name.
     * @param password the password.
     * @param count the number of folders.
     * @return the archive path.
     * @throws IOException if writing fails.
     */
    private Path writeArchive(final String name, final String password, final int count) throws IOException {
        final Path path = newTempPath(name);
        try (SevenZOutputFile out = new SevenZOutputFile(path.toFile(), password.toCharArray())) {
            out.setContentCompression(SevenZMethod.COPY);
            for (int i = 0; i < count; i++) {
                final SevenZArchiveEntry entry = new SevenZArchiveEntry();
                entry.setName("entry-" + i);
                out.putArchiveEntry(entry);
                out.write(new byte[] {1, 2, 3});
                out.closeArchiveEntry();
            }
        }
        return path;
    }
}
