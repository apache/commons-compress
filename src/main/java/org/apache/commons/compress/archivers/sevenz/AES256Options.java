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

import java.security.GeneralSecurityException;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;

import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import org.apache.commons.compress.archivers.ArchiveException;

/**
 * Options for {@link SevenZMethod#AES256SHA256} encoder.
 *
 * @since 1.23
 * @see AES256SHA256Decoder
 */
final class AES256Options {

    private static final byte[] EMPTY_BYTE_ARRAY = {};

    /**
     * Base-2 logarithm of the number of key derivation iterations.
     */
    private static final int NUM_CYCLES_POWER = 19;

    static final String ALGORITHM = "AES";

    static final String TRANSFORMATION = "AES/CBC/NoPadding";

    static SecretKeySpec newSecretKeySpec(final byte[] bytes) {
        return new SecretKeySpec(bytes, ALGORITHM);
    }

    private static byte[] randomBytes(final int size) throws ArchiveException {
        final byte[] bytes = new byte[size];
        try {
            SecureRandom.getInstanceStrong().nextBytes(bytes);
        } catch (final NoSuchAlgorithmException e) {
            throw new ArchiveException("No strong secure random available to generate strong AES key.", (Throwable) e);
        }
        return bytes;
    }

    private final byte[] iv;

    private final SecretKey aesKey;

    /**
     * Creates encryption options with an empty salt and a random IV.
     *
     * @param password password used for encryption.
     * @throws ArchiveException if key derivation or IV generation fails.
     */
    AES256Options(final char[] password) throws ArchiveException {
        iv = randomBytes(16);
        aesKey = newSecretKeySpec(AES256SHA256Decoder.sha256Password(password, NUM_CYCLES_POWER, EMPTY_BYTE_ARRAY));
    }

    /**
     * Creates options sharing the derived key with a fresh random IV.
     *
     * @param options the options whose derived key to reuse.
     * @throws ArchiveException if IV generation fails.
     */
    private AES256Options(final AES256Options options) throws ArchiveException {
        aesKey = options.aesKey;
        iv = randomBytes(16);
    }

    byte[] getIv() {
        return iv;
    }

    int getNumCyclesPower() {
        return NUM_CYCLES_POWER;
    }

    byte[] getSalt() {
        return EMPTY_BYTE_ARRAY;
    }

    /**
     * Creates an initialized cipher for one encoder stream.
     *
     * @return a new cipher using this key and IV.
     * @throws ArchiveException if the cipher cannot be initialized.
     */
    Cipher newCipher() throws ArchiveException {
        try {
            final Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.ENCRYPT_MODE, aesKey, new IvParameterSpec(iv));
            return cipher;
        } catch (final GeneralSecurityException e) {
            throw new ArchiveException("Encryption error (Check JCE Unlimited Strength Jurisdiction Policy Files installation).", (Throwable) e);
        }
    }

    /**
     * Creates options with the same derived key and a fresh random IV.
     *
     * <p>
     * CBC requires an unpredictable IV for each independently encrypted stream. Reusing an IV with the same key reveals matching leading blocks of the
     * encryption input. The salt and cycle count are preserved, and the expensive key derivation is not repeated.
     * </p>
     *
     * @return options with a fresh random IV.
     * @throws ArchiveException if IV generation fails.
     */
    AES256Options withFreshIv() throws ArchiveException {
        return new AES256Options(this);
    }
}
