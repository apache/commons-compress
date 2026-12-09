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

import java.util.Arrays;
import java.util.Collections;

import org.apache.commons.compress.harmony.pack200.Pack200Exception;
import org.apache.commons.compress.harmony.unpack200.bytecode.ByteCode;
import org.apache.commons.compress.harmony.unpack200.bytecode.CodeAttribute;
import org.apache.commons.compress.harmony.unpack200.bytecode.OperandManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Tests {@link SwitchForm}.
 */
class SwitchFormTest {

    private static void assertRewrite(final int opcode, final int padding, final int[] body, final int[] actual) {
        final int[] expected = new int[1 + padding + body.length];
        expected[0] = opcode;
        System.arraycopy(body, 0, expected, 1 + padding, body.length);
        assertArrayEquals(expected, actual);
    }

    private static OperandManager newOperandManager(final int caseCount, final int[] caseValues, final int[] labels) {
        final int[] empty = {};
        return new OperandManager(new int[] { caseCount }, caseValues, empty, empty, empty, labels, empty, empty, empty, empty, empty, empty, empty, empty,
                empty, empty, empty, empty, empty, empty, empty);
    }

    private static int[] rewrite(final int opcode, final int prefixLength, final int caseCount, final int[] caseValues, final int[] labels)
            throws Pack200Exception {
        // All four alignments, with a one-byte instruction immediately before the switch and a return after it.
        final byte[] packed = new byte[prefixLength + 3];
        packed[prefixLength] = 3; // iconst_0
        packed[prefixLength + 1] = (byte) opcode;
        packed[prefixLength + 2] = (byte) 177; // return
        final CodeAttribute attribute = new CodeAttribute(1, 0, packed, null, newOperandManager(caseCount, caseValues, labels), Collections.emptyList());
        return attribute.byteCodes.get(prefixLength + 1).getRewrite();
    }

    @Test
    void testInvalidTargetDoesNotModifyRewrite() throws Pack200Exception {
        final LookupSwitchForm form = new LookupSwitchForm(171, "lookupswitch");
        final ByteCode byteCode = ByteCode.getByteCode(171);
        byteCode.setByteCodeIndex(0);
        form.setByteCodeOperands(byteCode, newOperandManager(1, new int[] { 0 }, new int[] { 0, 1 }), 0);
        final int[] original = byteCode.getRewrite().clone();
        final CodeAttribute attribute = new CodeAttribute(0, 0, new byte[0], null, null, Collections.emptyList());
        assertThrows(IndexOutOfBoundsException.class, () -> form.fixUpByteCodeTargets(byteCode, attribute));
        assertArrayEquals(original, byteCode.getRewrite());
    }

    @ParameterizedTest
    @ValueSource(ints = { 170, 171 })
    @Timeout(10)
    void testLargeSwitch(final int opcode) throws Pack200Exception {
        // An oversized switch exercises the linear scan with ample time for slow CI machines.
        final int caseCount = 200_000;
        final int[] caseValues = new int[opcode == 170 ? 1 : caseCount];
        for (int index = 0; index < caseValues.length; index++) {
            caseValues[index] = index;
        }
        final int[] actual = rewrite(opcode, 0, caseCount, caseValues, new int[caseCount + 1]);
        // Every target points back to the switch itself, so all rewritten offsets are zero.
        assertArrayEquals(new int[4], Arrays.copyOfRange(actual, 3, 7));
        final int stride = opcode == 170 ? 4 : 8;
        for (int position = 15; position < actual.length; position += stride) {
            assertEquals(0, actual[position]);
            assertEquals(0, actual[position + 1]);
            assertEquals(0, actual[position + 2]);
            assertEquals(0, actual[position + 3]);
        }
    }

    @ParameterizedTest
    @ValueSource(ints = { 0, 1, 2, 3 })
    void testLookupSwitch(final int prefixLength) throws Pack200Exception {
        final int padding = 3 - (prefixLength + 1) % 4;
        final int forwardOffset = 33 + padding;
        final int[] body = {
                -1, 255, 255, 255, // default: previous instruction
                0, 0, 0, 3, // npairs
                -128, 0, 0, 0, 0, 0, 0, forwardOffset, // minimum int: next instruction
                -1, 255, 255, 255, -1, 255, 255, 255, // -1: previous instruction
                127, 255, 255, 255, 0, 0, 0, 0 // maximum int: switch itself
        };
        assertRewrite(171, padding, body,
                rewrite(171, prefixLength, 3, new int[] { Integer.MIN_VALUE, -1, Integer.MAX_VALUE }, new int[] { -1, 1, -1, 0 }));
    }

    @ParameterizedTest
    @ValueSource(ints = { 0, 1, 2, 3 })
    void testLookupSwitchWithoutCases(final int prefixLength) throws Pack200Exception {
        final int padding = 3 - (prefixLength + 1) % 4;
        final int[] body = { 0, 0, 0, 9 + padding, 0, 0, 0, 0 };
        assertRewrite(171, padding, body, rewrite(171, prefixLength, 0, new int[0], new int[] { 1 }));
    }

    @Test
    void testMissingPlaceholder() throws Pack200Exception {
        final ByteCode byteCode = ByteCode.getByteCode(171);
        byteCode.setByteCodeIndex(0);
        byteCode.setByteCodeTargets(new int[] { 0, 0 });
        byteCode.setRewrite(new int[] { 171, -1, -1, -1, -1, 0, -1, -1, -1 });
        final CodeAttribute attribute = new CodeAttribute(0, 0, new byte[0], null, null, Collections.emptyList());
        final LookupSwitchForm form = new LookupSwitchForm(171, "lookupswitch");
        final IllegalArgumentException exception = assertThrows(IllegalArgumentException.class, () -> form.fixUpByteCodeTargets(byteCode, attribute));
        assertEquals("Trying to rewrite " + form + " but there is no room for 4 bytes", exception.getMessage());
        assertArrayEquals(new int[] { 171, 0, 0, 0, 0, 0, -1, -1, -1 }, byteCode.getRewrite());
    }

    @ParameterizedTest
    @ValueSource(ints = { 170, 171 })
    void testSingleCase(final int opcode) throws Pack200Exception {
        final int[] body = opcode == 170
                ? new int[] { 0, 0, 0, 19, -1, 255, 255, 255, -1, 255, 255, 255, -1, 255, 255, 255 }
                : new int[] { 0, 0, 0, 19, 0, 0, 0, 1, -1, 255, 255, 255, -1, 255, 255, 255 };
        assertRewrite(opcode, 2, body, rewrite(opcode, 0, 1, new int[] { -1 }, new int[] { 1, -1 }));
    }

    @ParameterizedTest
    @ValueSource(ints = { 0, 1, 2, 3 })
    void testTableSwitch(final int prefixLength) throws Pack200Exception {
        final int padding = 3 - (prefixLength + 1) % 4;
        final int forwardOffset = 25 + padding;
        final int[] body = {
                -1, 255, 255, 255, // default: previous instruction
                -1, 255, 255, 255, // low: -1
                0, 0, 0, 1, // high: 1
                0, 0, 0, forwardOffset, // next instruction
                -1, 255, 255, 255, // previous instruction
                0, 0, 0, 0 // switch itself
        };
        assertRewrite(170, padding, body, rewrite(170, prefixLength, 3, new int[] { -1 }, new int[] { -1, 1, -1, 0 }));
    }
}
