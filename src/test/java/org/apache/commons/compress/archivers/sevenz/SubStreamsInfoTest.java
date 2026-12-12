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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.apache.commons.compress.MemoryLimitException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Tests substream allocation estimates and configured memory limits.
 */
class SubStreamsInfoTest {

    @ParameterizedTest
    @CsvSource({"0, 0", "1, 24", "63, 1016", "64, 1032", "65, 1056", "127, 2048", "128, 2064", "131072, 2113536",
            "2147483647, 34628173808"})
    void testEstimateSizeBytes(final int count, final long bytes) {
        assertEquals(bytes, SubStreamsInfo.estimateSizeBytes(count));
    }

    @ParameterizedTest
    @ValueSource(ints = {Integer.MAX_VALUE - 1, Integer.MAX_VALUE})
    void testHugeCount(final int count) {
        final MemoryLimitException exception = assertThrows(MemoryLimitException.class, () -> new SubStreamsInfo(count, 1));
        assertEquals(33_816_576, exception.getMemoryNeededInKb());
        assertEquals(1, exception.getMemoryLimitInKiBLong());
    }

    @ParameterizedTest
    @CsvSource({"1, 1", "63, 1", "64, 2", "65, 2", "127, 2", "128, 3", "131072, 2064", "131073, 2065"})
    void testMemoryLimit(final int count, final int memoryKiB) throws MemoryLimitException {
        final SubStreamsInfo info = new SubStreamsInfo(count, memoryKiB);
        assertEquals(count, info.crcs.length);
        assertEquals(count, info.unpackSizes.length);
        assertEquals(0, info.hasCrc.cardinality());
        final MemoryLimitException exception = assertThrows(MemoryLimitException.class, () -> new SubStreamsInfo(count, memoryKiB - 1));
        assertEquals(memoryKiB, exception.getMemoryNeededInKb());
        assertEquals(memoryKiB - 1, exception.getMemoryLimitInKiBLong());
    }

    @Test
    void testNegativeLimit() {
        assertThrows(MemoryLimitException.class, () -> new SubStreamsInfo(0, -1));
    }

    @Test
    void testZeroLimit() throws MemoryLimitException {
        final SubStreamsInfo info = new SubStreamsInfo(0, 0);
        assertEquals(0, info.crcs.length);
        assertEquals(0, info.unpackSizes.length);
        assertEquals(0, info.hasCrc.size());
    }
}
