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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.security.InvalidAlgorithmParameterException;
import java.util.Arrays;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;

import org.apache.commons.compress.archivers.ArchiveException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Tests per-stream AES options and cipher ownership.
 */
class AES256OptionsTest {

    @Test
    void testIndependentCiphers() throws Exception {
        final AES256Options options = new AES256Options("password".toCharArray(), new byte[0], new byte[16], 1);
        final Cipher first = options.newCipher();
        final Cipher second = options.newCipher();
        assertNotSame(first, second);
        final byte[] block = new byte[16];
        Arrays.fill(block, (byte) 42);
        final byte[] expected = options.newCipher().doFinal(block);
        // Interleave two streams so sharing a mutable cipher would discard the first stream's buffered input.
        first.update(block, 0, 8);
        assertArrayEquals(expected, second.doFinal(block));
        assertArrayEquals(expected, first.doFinal(block, 8, 8));
    }

    @Test
    void testInvalidIv() throws ArchiveException {
        final AES256Options options = new AES256Options("password".toCharArray(), new byte[0], new byte[1], 1);
        final ArchiveException exception = assertThrows(ArchiveException.class, options::newCipher);
        assertEquals(InvalidAlgorithmParameterException.class, exception.getCause().getClass());
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1, 5})
    void testWithFreshIvPreservesKeyDerivationParameters(final int cycles) throws Exception {
        final char[] password = "password".toCharArray();
        final byte[] salt = {1, 2, 3, 4, 5, 6, 7, 8};
        final byte[] iv = new byte[16];
        final AES256Options original = new AES256Options(password, salt, iv, cycles);
        // The caller may discard the password before subsequent entries are written.
        Arrays.fill(password, '\0');
        final AES256Options fresh = original.withFreshIv();
        assertNotSame(original, fresh);
        assertArrayEquals(salt, fresh.getSalt());
        assertEquals(cycles, fresh.getNumCyclesPower());
        assertArrayEquals(iv, original.getIv());
        assertEquals(16, fresh.getIv().length);
        assertFalse(Arrays.equals(original.getIv(), fresh.getIv()));

        final byte[] plaintext = new byte[32];
        Arrays.fill(plaintext, (byte) 42);
        final byte[] encrypted = fresh.newCipher().doFinal(plaintext);
        final Cipher decoder = Cipher.getInstance(AES256Options.TRANSFORMATION);
        decoder.init(Cipher.DECRYPT_MODE,
                AES256Options.newSecretKeySpec(AES256SHA256Decoder.sha256Password("password".toCharArray(), cycles, salt)), new IvParameterSpec(fresh.getIv()));
        assertArrayEquals(plaintext, decoder.doFinal(encrypted));
        assertFalse(Arrays.equals(original.newCipher().doFinal(plaintext), encrypted));
    }
}
