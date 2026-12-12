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
package org.apache.commons.compress.harmony.unpack200.bytecode.forms;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Tests {@link VariableInstructionForm}.
 */
class VariableInstructionFormTest {

    @Test
    void testNextRewrite4Bytes() {
        final VariableInstructionForm form = new LookupSwitchForm(171, "lookupswitch");
        final int[] rewrite = { 171, -1, -1, -1, -1, 42, -1, -1, -1, -1, -1, -1, -1, -1 };
        final int nextPosition = form.setNextRewrite4Bytes(-1, rewrite, 5);
        assertEquals(10, nextPosition);
        assertArrayEquals(new int[] { 171, -1, -1, -1, -1, 42, -1, 255, 255, 255, -1, -1, -1, -1 }, rewrite);
        assertEquals(14, form.setNextRewrite4Bytes(0x12345678, rewrite, nextPosition));
        assertArrayEquals(new int[] { 171, -1, -1, -1, -1, 42, -1, 255, 255, 255, 0x12, 0x34, 0x56, 0x78 }, rewrite);
    }

    @ParameterizedTest
    @ValueSource(ints = { 0, 1, 3, 4, 5 })
    void testNextRewrite4BytesWithoutPlaceholder(final int startPosition) {
        final VariableInstructionForm form = new LookupSwitchForm(171, "lookupswitch");
        final int[] rewrite = { 171, -1, -1, -1, 0 };
        final int[] original = rewrite.clone();
        final IllegalArgumentException exception = assertThrows(IllegalArgumentException.class, () -> form.setNextRewrite4Bytes(0, rewrite, startPosition));
        assertEquals("Trying to rewrite " + form + " but there is no room for 4 bytes", exception.getMessage());
        assertArrayEquals(original, rewrite);
    }

    @Test
    void testRewrite4BytesFromStart() {
        final VariableInstructionForm form = new LookupSwitchForm(171, "lookupswitch");
        final int[] rewrite = { 171, -1, -1, -1, -1, -1, -1, -1, -1 };
        form.setRewrite4Bytes(-1, rewrite);
        assertArrayEquals(new int[] { 171, -1, 255, 255, 255, -1, -1, -1, -1 }, rewrite);
        form.setRewrite4Bytes(0, rewrite);
        assertArrayEquals(new int[] { 171, -1, 255, 255, 255, 0, 0, 0, 0 }, rewrite);
        assertThrows(IllegalArgumentException.class, () -> form.setRewrite4Bytes(0, rewrite));
    }
}
