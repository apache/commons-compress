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

import java.io.IOException;
import java.util.Arrays;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

import org.apache.commons.compress.archivers.ArchiveException;
import org.apache.commons.io.function.IOSupplier;

/**
 * Caches derived AES keys for the fixed password of one {@link SevenZFile}.
 *
 * <p>
 * Header and entry decoding share at most 32 keys, indexed by salt contents and the base-2 logarithm of the KDF round count. Least recently used keys are
 * evicted when the cache is full. Repeated inputs avoid derivation only while their keys remain cached; this does not bound the total derivation work.
 * The decoder bypasses this cache for the special {@code 0x3f} key construction, which does not use the iterative KDF.
 * </p>
 *
 * <p>
 * Eviction and closure overwrite the cache's key arrays as a best effort to reduce retention. Copies held by callers or cryptographic providers are outside
 * this cache's control. Like its owning archive, this class is not thread-safe.
 * </p>
 */
final class AES256SHA256KeyCache implements AutoCloseable {

    /**
     * Identifies the derivation inputs other than the archive's fixed password.
     */
    private static final class Key {

        /**
         * The base-2 logarithm of the KDF round count.
         */
        private final int numCyclesPower;

        /**
         * A private copy of the salt.
         */
        private final byte[] salt;

        /**
         * Constructs a key from the derivation inputs.
         *
         * @param numCyclesPower the base-2 logarithm of the KDF round count.
         * @param salt the salt to copy.
         */
        private Key(final int numCyclesPower, final byte[] salt) {
            this.numCyclesPower = numCyclesPower;
            this.salt = salt.clone();
        }

        @Override
        public boolean equals(final Object obj) {
            if (this == obj) {
                return true;
            }
            if (!(obj instanceof Key)) {
                return false;
            }
            final Key other = (Key) obj;
            return numCyclesPower == other.numCyclesPower && Arrays.equals(salt, other.salt);
        }

        @Override
        public int hashCode() {
            return 31 * numCyclesPower + Arrays.hashCode(salt);
        }
    }

    /**
     * The maximum number of derived keys retained per archive.
     *
     * <p>
     * A fixed capacity of 32 permits reuse across multiple derivation inputs while limiting retained AES-256 key bytes to 1 KiB, excluding salts and object
     * overhead. The entry count follows the precedent of 7-Zip's global key cache, although this cache is scoped to one archive. This is a pragmatic cache
     * policy choice, not a 7z format requirement or a bound on total derivation work. Revisiting more than 32 inputs can cause repeated eviction and
     * derivation.
     * </p>
     */
    private static final int MAX_ENTRIES = 32;

    /**
     * Keys ordered from least to most recently accessed.
     */
    private final Map<Key, byte[]> keys = new LinkedHashMap<>(MAX_ENTRIES, 0.75f, true);

    /**
     * Whether this cache has been closed.
     */
    private boolean closed;

    /**
     * Constructs an empty cache.
     */
    AES256SHA256KeyCache() {
        // No key material is retained until the first derivation.
    }

    @Override
    public void close() {
        closed = true;
        keys.values().forEach(key -> Arrays.fill(key, (byte) 0));
        keys.clear();
    }

    /**
     * Gets a copy of a cached key, deriving and retaining it on a cache miss.
     *
     * @param numCyclesPower the base-2 logarithm of the KDF round count.
     * @param salt the derivation salt.
     * @param deriveKey supplies a newly allocated key for these inputs and the archive's fixed password; ownership of that array transfers to this cache.
     * @return a copy of the derived key that the caller may modify.
     * @throws IOException if this cache is closed or derivation fails.
     */
    byte[] getKey(final int numCyclesPower, final byte[] salt, final IOSupplier<byte[]> deriveKey) throws IOException {
        if (closed) {
            throw new ArchiveException("AES key cache is closed");
        }
        final Key key = new Key(numCyclesPower, salt);
        byte[] value = keys.get(key);
        if (value == null) {
            value = deriveKey.get();
            if (keys.size() == MAX_ENTRIES) {
                final Iterator<byte[]> iterator = keys.values().iterator();
                Arrays.fill(iterator.next(), (byte) 0);
                iterator.remove();
            }
            keys.put(key, value);
        }
        return value.clone();
    }
}
