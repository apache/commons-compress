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

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.apache.commons.compress.archivers.ArchiveException;
import org.apache.commons.io.function.IOSupplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Tests bounded key reuse, defensive copies, and explicit key cleanup.
 */
class AES256SHA256KeyCacheTest {

    @Test
    void testCloseClearsOwnedKeysAndPreventsReuse() throws IOException {
        final byte[] owned = {1, 2, 3};
        final AES256SHA256KeyCache cache = new AES256SHA256KeyCache();
        final byte[] copy = cache.getKey(1, new byte[0], () -> owned);
        cache.close();
        cache.close();
        assertArrayEquals(new byte[owned.length], owned);
        assertArrayEquals(new byte[] {1, 2, 3}, copy);
        assertThrows(ArchiveException.class, () -> cache.getKey(1, new byte[0], () -> fail("Must not derive after close")));
    }

    @Test
    void testCyclingMoreTuplesThanCapacity() throws IOException {
        final AtomicInteger derivations = new AtomicInteger();
        try (AES256SHA256KeyCache cache = new AES256SHA256KeyCache()) {
            for (int i = 0; i < 99; i++) {
                cache.getKey(1, new byte[] {(byte) (i % 33)}, () -> {
                    derivations.incrementAndGet();
                    return new byte[32];
                });
            }
            assertEquals(99, derivations.get());
        }
    }

    @Test
    void testDistinctInputsAndSaltCopy() throws IOException {
        final AtomicInteger derivations = new AtomicInteger();
        final IOSupplier<byte[]> derive = () -> new byte[] {(byte) derivations.incrementAndGet()};
        final byte[] salt = {0, 31};
        try (AES256SHA256KeyCache cache = new AES256SHA256KeyCache()) {
            assertArrayEquals(new byte[] {1}, cache.getKey(1, salt, derive));
            salt[0] = 1;
            salt[1] = 0; // Same Arrays.hashCode as {0, 31}, but a different salt.
            assertArrayEquals(new byte[] {2}, cache.getKey(1, salt, derive));
            assertArrayEquals(new byte[] {3}, cache.getKey(2, salt, derive));
            assertArrayEquals(new byte[] {1}, cache.getKey(1, new byte[] {0, 31}, derive));
            assertEquals(3, derivations.get());
        }
    }

    @Test
    void testEvictionClearsLeastRecentlyUsedKey() throws IOException {
        final List<byte[]> owned = new ArrayList<>();
        try (AES256SHA256KeyCache cache = new AES256SHA256KeyCache()) {
            for (int i = 0; i < 32; i++) {
                final byte[] value = {(byte) (i + 1)};
                owned.add(value);
                cache.getKey(1, new byte[] {(byte) i}, () -> value);
            }
            final byte[] firstCopy = cache.getKey(1, new byte[] {0}, () -> fail("Expected cache hit"));
            cache.getKey(1, new byte[] {32}, () -> new byte[] {33});
            assertArrayEquals(new byte[] {0}, owned.get(1));
            assertArrayEquals(new byte[] {1}, owned.get(0));
            assertArrayEquals(new byte[] {1}, firstCopy);
            assertArrayEquals(new byte[] {99}, cache.getKey(1, new byte[] {1}, () -> new byte[] {99}));
            assertArrayEquals(new byte[] {0}, owned.get(2));
        }
        for (final byte[] value : owned) {
            assertArrayEquals(new byte[value.length], value);
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 32})
    void testFailedDerivationDoesNotEvictOrCache(final int initialSize) throws IOException {
        final IOException failure = new IOException("Derivation failed");
        final List<byte[]> owned = new ArrayList<>();
        try (AES256SHA256KeyCache cache = new AES256SHA256KeyCache()) {
            for (int i = 0; i < initialSize; i++) {
                final byte[] value = {(byte) (i + 1)};
                owned.add(value);
                cache.getKey(1, new byte[] {(byte) i}, () -> value);
            }
            assertSame(failure, assertThrows(IOException.class, () -> cache.getKey(1, new byte[] {32}, () -> {
                throw failure;
            })));
            for (int i = 0; i < initialSize; i++) {
                assertArrayEquals(new byte[] {(byte) (i + 1)}, owned.get(i));
                assertArrayEquals(owned.get(i), cache.getKey(1, new byte[] {(byte) i}, () -> fail("Failed derivation must not evict existing keys")));
            }
            assertArrayEquals(new byte[] {42}, cache.getKey(1, new byte[] {32}, () -> new byte[] {42}));
        }
    }

    @Test
    void testIdenticalInputsDeriveOnceAndReturnCopies() throws IOException {
        final AtomicInteger derivations = new AtomicInteger();
        final IOSupplier<byte[]> derive = () -> {
            derivations.incrementAndGet();
            return new byte[] {42};
        };
        try (AES256SHA256KeyCache cache = new AES256SHA256KeyCache()) {
            final byte[] first = cache.getKey(19, new byte[] {1}, derive);
            first[0] = 0;
            for (int i = 0; i < 50; i++) {
                final byte[] copy = cache.getKey(19, new byte[] {1}, derive);
                assertArrayEquals(new byte[] {42}, copy);
                copy[0] = 0;
            }
            assertEquals(1, derivations.get());
        }
    }
}
