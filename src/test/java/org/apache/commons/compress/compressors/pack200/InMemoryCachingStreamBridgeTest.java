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

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;

import org.apache.commons.compress.MemoryLimitException;
import org.apache.commons.io.IOUtils;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Tests {@link InMemoryCachingStreamBridge}.
 */
class InMemoryCachingStreamBridgeTest {

    @Test
    void testExactLimit() throws Exception {
        try (InMemoryCachingStreamBridge bridge = new InMemoryCachingStreamBridge(1)) {
            final byte[] expected = new byte[1024];
            expected[0] = 42;
            bridge.write(expected[0]);
            bridge.write(expected, 1, expected.length - 1);
            bridge.write(expected, expected.length, 0);
            final MemoryLimitException exception = assertThrows(MemoryLimitException.class, () -> bridge.write(1));
            assertEquals(2, exception.getMemoryNeededInKb());
            assertEquals(1, exception.getMemoryLimitInKb());
            assertEquals(1, exception.getMemoryLimitInKiBLong());
            assertThrows(MemoryLimitException.class, () -> bridge.write(new byte[1]));
            try (InputStream input = bridge.getInputStream()) {
                assertArrayEquals(expected, IOUtils.toByteArray(input));
            }
        }
    }

    @Test
    void testInputViewPreservesMarkResetAndSnapshot() throws Exception {
        try (InMemoryCachingStreamBridge bridge = new InMemoryCachingStreamBridge(-1)) {
            final byte[] expected = new byte[8193];
            for (int i = 0; i < expected.length; i++) {
                expected[i] = (byte) i;
            }
            bridge.write(expected);
            try (InputStream input = bridge.getInputStream()) {
                assertTrue(input.markSupported());
                input.mark(expected.length);
                assertEquals(expected.length, input.available());
                assertEquals(0, input.read());
                assertEquals(1024, input.skip(1024));
                input.reset();
                bridge.write(42);
                assertArrayEquals(expected, IOUtils.toByteArray(input));
                assertEquals(-1, input.read());
            }
        }
    }

    @Test
    void testInvalidWritesDoNotConsumeLimit() throws Exception {
        try (InMemoryCachingStreamBridge bridge = new InMemoryCachingStreamBridge(1)) {
            final byte[] bytes = new byte[1024];
            assertThrows(NullPointerException.class, () -> bridge.write(null, 0, 1));
            assertThrows(IndexOutOfBoundsException.class, () -> bridge.write(bytes, -1, 1));
            assertThrows(IndexOutOfBoundsException.class, () -> bridge.write(bytes, 0, -1));
            assertThrows(IndexOutOfBoundsException.class, () -> bridge.write(bytes, bytes.length, 1));
            assertThrows(IndexOutOfBoundsException.class, () -> bridge.write(bytes, 1, Integer.MAX_VALUE));
            bridge.write(bytes);
            try (InputStream input = bridge.getInputStream()) {
                assertArrayEquals(bytes, IOUtils.toByteArray(input));
            }
        }
    }

    @Test
    void testRejectedBulkWriteDoesNotConsumeLimit() throws Exception {
        try (InMemoryCachingStreamBridge bridge = new InMemoryCachingStreamBridge(1)) {
            bridge.write(new byte[1023]);
            assertThrows(MemoryLimitException.class, () -> bridge.write(new byte[2], 0, 2));
            bridge.write(42);
            try (InputStream input = bridge.getInputStream()) {
                final byte[] bytes = IOUtils.toByteArray(input);
                assertEquals(1024, bytes.length);
                assertEquals(42, bytes[1023]);
            }
        }
    }

    @ParameterizedTest
    @ValueSource(ints = { -1, -2, Integer.MIN_VALUE, Integer.MAX_VALUE })
    void testUnrestrictiveLimits(final int limit) throws Exception {
        try (InMemoryCachingStreamBridge bridge = new InMemoryCachingStreamBridge(limit)) {
            final byte[] bytes = new byte[8193];
            bridge.write(bytes);
            try (InputStream input = bridge.getInputStream()) {
                assertArrayEquals(bytes, IOUtils.toByteArray(input));
            }
        }
    }

    @Test
    void testZeroLimit() throws Exception {
        try (InMemoryCachingStreamBridge bridge = new InMemoryCachingStreamBridge(0)) {
            bridge.write(new byte[0]);
            final MemoryLimitException exception = assertThrows(MemoryLimitException.class, () -> bridge.write(0));
            assertEquals(1, exception.getMemoryNeededInKb());
            assertEquals(0, exception.getMemoryLimitInKb());
            assertThrows(MemoryLimitException.class, () -> bridge.write(new byte[1]));
            try (InputStream input = bridge.getInputStream()) {
                assertEquals(-1, input.read());
            }
        }
    }
}
