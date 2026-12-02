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
package org.apache.commons.compress;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * Tests {@link AbstractCompressBuilder}.
 */
class AbstractCompressBuilderTest {

    private static class TestBuilder extends AbstractCompressBuilder<Object, TestBuilder> {

        @Override
        public Object get() {
            throw new UnsupportedOperationException();
        }
    }

    @ParameterizedTest
    @CsvSource({ "0, 0", "1, 0", "128, 125", "1024, 1000", "2147483, 2097151", "2147484, 2097152", "2147483647, 2097151999", "-1, 0", "-1024, -1000",
            "-2147483648, -2097152000" })
    void testKilobyteConversion(final int memoryLimitKb, final int expectedKiB) {
        final TestBuilder builder = new TestBuilder();
        assertSame(builder, builder.setMemoryLimitKb(memoryLimitKb));
        assertEquals(expectedKiB, builder.getMemoryLimitKiB());
    }
}
