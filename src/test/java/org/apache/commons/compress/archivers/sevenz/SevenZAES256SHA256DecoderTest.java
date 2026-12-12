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
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.ObjectInputStream;
import java.security.GeneralSecurityException;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicInteger;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;

import org.apache.commons.compress.PasswordRequiredException;
import org.apache.commons.compress.archivers.ArchiveException;
import org.apache.commons.io.IOUtils;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Tests for class {@link AES256SHA256Decoder}.
 *
 * @see AES256SHA256Decoder
 **/
class SevenZAES256SHA256DecoderTest {

    /**
     * Creates AES properties with a one-byte salt and an implicit zero IV.
     *
     * @param numCyclesPower the encoded base-2 logarithm of the KDF round count, or {@code 0x3f} for the special construction.
     * @return the coder.
     */
    private static Coder coder(final int numCyclesPower) {
        return coder(numCyclesPower, new byte[] {42}, new byte[0]);
    }

    /**
     * Creates AES properties for the given derivation inputs and IV.
     *
     * @param numCyclesPower the encoded base-2 logarithm of the KDF round count, or {@code 0x3f} for the special construction.
     * @param salt the salt, at most 16 bytes.
     * @param iv the IV, at most 16 bytes.
     * @return the coder.
     */
    private static Coder coder(final int numCyclesPower, final byte[] salt, final byte[] iv) {
        final byte[] properties = new byte[2 + salt.length + iv.length];
        properties[0] = (byte) (numCyclesPower | (salt.length == 0 ? 0 : 0x80) | (iv.length == 0 ? 0 : 0x40));
        properties[1] = (byte) ((salt.length == 0 ? 0 : (salt.length - 1) << 4) | (iv.length == 0 ? 0 : iv.length - 1));
        System.arraycopy(salt, 0, properties, 2, salt.length);
        System.arraycopy(iv, 0, properties, 2 + salt.length, iv.length);
        return new Coder(SevenZMethod.AES256SHA256.getId(), 1, 1, properties);
    }

    /**
     * Encrypts one block with a known key for decoder comparisons.
     *
     * @param key the AES key.
     * @param iv the full 16-byte IV.
     * @return the encrypted block.
     * @throws GeneralSecurityException if encryption fails.
     */
    private static byte[] encrypt(final byte[] key, final byte[] iv) throws GeneralSecurityException {
        final Cipher cipher = Cipher.getInstance(AES256Options.TRANSFORMATION);
        cipher.init(Cipher.ENCRYPT_MODE, AES256Options.newSecretKeySpec(key), new IvParameterSpec(iv));
        return cipher.doFinal(new byte[16]);
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1, 19, 24})
    void testCachedDerivationMatchesUncached(final int numCyclesPower) throws Exception {
        final byte[] password = {1, 2, 3};
        final byte[] expected = AES256SHA256Decoder.sha256Password(password, numCyclesPower, new byte[] {42});
        final byte[] encrypted = encrypt(expected, new byte[16]);
        final AES256SHA256Decoder decoder = new AES256SHA256Decoder();
        try (InputStream in = decoder.decode("test", new ByteArrayInputStream(encrypted), 16, coder(numCyclesPower), password, Integer.MAX_VALUE)) {
            assertArrayEquals(new byte[16], IOUtils.toByteArray(in));
        }
        try (AES256SHA256KeyCache cache = new AES256SHA256KeyCache()) {
            for (int i = 0; i < 2; i++) {
                try (InputStream in = decoder.decode("test", new ByteArrayInputStream(encrypted), coder(numCyclesPower), password, cache)) {
                    assertArrayEquals(new byte[16], IOUtils.toByteArray(in));
                }
            }
            assertArrayEquals(expected, cache.getKey(numCyclesPower, new byte[] {42}, () -> {
                throw new IOException("Expected a cache hit");
            }));
        }
    }

    @Test
    void testCacheSeparatesDerivationInputs() throws Exception {
        final byte[] password = {1, 2, 3};
        final byte[][] salts = {{}, {42}, {43}, new byte[16]};
        final byte[][] ivs = {{}, {7}, new byte[16]};
        Arrays.fill(ivs[2], (byte) 7);
        final AES256SHA256Decoder decoder = new AES256SHA256Decoder();
        try (AES256SHA256KeyCache cache = new AES256SHA256KeyCache()) {
            for (int repeat = 0; repeat < 2; repeat++) {
                for (final byte[] salt : salts) {
                    for (final int numCyclesPower : new int[] {1, 2}) {
                        final byte[] key = AES256SHA256Decoder.sha256Password(password, numCyclesPower, salt);
                        for (final byte[] iv : ivs) {
                            final byte[] encrypted = encrypt(key, Arrays.copyOf(iv, 16));
                            final Coder coder = coder(numCyclesPower, salt, iv);
                            try (InputStream in = decoder.decode("test", new ByteArrayInputStream(encrypted), coder, password, cache)) {
                                assertArrayEquals(new byte[16], IOUtils.toByteArray(in));
                            }
                        }
                    }
                }
            }
        }
    }

    @Test
    void testDecodeWithNonEmptyString() throws IOException {
        final AES256SHA256Decoder aES256SHA256Decoder = new AES256SHA256Decoder();
        try (BufferedInputStream bufferedInputStream = new BufferedInputStream(null, 3138)) {
            final byte[] byteArray = new byte[8];
            byteArray[1] = (byte) -72;
            final Coder coder = new Coder(null, 0, 0, byteArray);
            try (InputStream inputStream = aES256SHA256Decoder.decode("x", bufferedInputStream, 3138, coder, coder.properties, Integer.MAX_VALUE)) {
                final IOException e = assertThrows(ArchiveException.class, () -> new ObjectInputStream(inputStream), "Expecting exception: IOException");
                assertEquals("Salt size + IV size too long in 'x'", e.getMessage());
                assertEquals("org.apache.commons.compress.archivers.sevenz.AES256SHA256Decoder$AES256SHA256DecoderInputStream",
                        e.getStackTrace()[0].getClassName());
            }
        }
    }

    @Test
    void testMalformedProperties() throws IOException {
        final AES256SHA256Decoder decoder = new AES256SHA256Decoder();
        try (AES256SHA256KeyCache cache = new AES256SHA256KeyCache()) {
            for (final byte[] properties : new byte[][] {null, {}, {0}, {(byte) 0x80, 0}}) {
                final Coder coder = new Coder(SevenZMethod.AES256SHA256.getId(), 1, 1, properties);
                try (InputStream in = decoder.decode("test", new ByteArrayInputStream(new byte[0]), coder, new byte[] {1}, cache)) {
                    assertThrows(ArchiveException.class, in::read);
                }
            }
        }
    }

    @Test
    void testMissingPasswordCannotUseCachedKey() throws IOException {
        try (AES256SHA256KeyCache cache = new AES256SHA256KeyCache()) {
            cache.getKey(1, new byte[] {42}, () -> new byte[32]);
            final AES256SHA256Decoder decoder = new AES256SHA256Decoder();
            try (InputStream in = decoder.decode("test", new ByteArrayInputStream(new byte[0]), coder(1), null, cache)) {
                assertThrows(PasswordRequiredException.class, in::read);
            }
        }
    }

    @Test
    void testSpecialDerivationBypassesCache() throws Exception {
        final byte[] password = {1, 2, 3};
        final byte[] expected = new byte[32];
        expected[0] = 42;
        System.arraycopy(password, 0, expected, 1, password.length);
        final byte[] encrypted = encrypt(expected, new byte[16]);
        final AtomicInteger derivations = new AtomicInteger();
        try (AES256SHA256KeyCache cache = new AES256SHA256KeyCache()) {
            final AES256SHA256Decoder decoder = new AES256SHA256Decoder();
            try (InputStream in = decoder.decode("test", new ByteArrayInputStream(encrypted), coder(0x3f), password, cache)) {
                assertArrayEquals(new byte[16], IOUtils.toByteArray(in));
            }
            cache.getKey(0x3f, new byte[] {42}, () -> {
                derivations.incrementAndGet();
                return expected;
            });
            assertEquals(1, derivations.get());
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {25, 32, 62})
    void testUnsupportedCyclesRejectedBeforeDerivation(final int numCyclesPower) throws IOException {
        try (AES256SHA256KeyCache cache = new AES256SHA256KeyCache()) {
            final AES256SHA256Decoder decoder = new AES256SHA256Decoder();
            try (InputStream in = decoder.decode("test", new ByteArrayInputStream(new byte[0]), coder(numCyclesPower), new byte[] {1}, cache)) {
                final ArchiveException exception = assertThrows(ArchiveException.class, in::read);
                assertEquals("numCyclesPower " + numCyclesPower + " exceeds supported limit (24) in 'test'", exception.getMessage());
            }
        }
    }
}
