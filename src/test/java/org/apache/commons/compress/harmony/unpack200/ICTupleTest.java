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

package org.apache.commons.compress.harmony.unpack200;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.stream.Stream;

import org.apache.commons.lang3.StringUtils;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

class ICTupleTest {

    static Stream<Arguments> explicit() {
        return Stream.of(
                Arguments.of("Foo$$2$Local", null, "$2$Local", "$2$Local", "Foo$$2", false, false, true),
                Arguments.of("Red$Herring", "Red$Herring", null, "Herring", "Red$Herring", false, true, false),
                Arguments.of("X$1$Q", "X$1", "Q", "Q", "X$1", false, false, true),
                Arguments.of("X$1$Q", "Other", "Inner", "Inner", "Other", false, false, false),
                Arguments.of("X$Q", "Other$1", "Inner", "Inner", "Other$1", false, true, true),
                Arguments.of("Outer$123", "Other", "Inner", "Inner", "Other", false, true, false),
                Arguments.of("Outer$Inner", null, "123", "123", "Outer", true, true, false));
    }

    static Stream<Arguments> predicted() {
        return Stream.of(
                Arguments.of("orw/SimpleHelloWorld$SimpleHelloWorldInner", "SimpleHelloWorldInner", "orw/SimpleHelloWorld", false, true, false),
                Arguments.of("java/util/AbstractList$2$Local", "Local", "java/util/AbstractList$2", false, false, true),
                Arguments.of("java/util/AbstractList#2#Local", "Local", "java/util/AbstractList$2", false, false, true),
                Arguments.of("java/util/AbstractList$1", "1", "java/util/AbstractList", true, false, false),
                Arguments.of("Outer$Middle$Inner", "Inner", "Outer$Middle", false, true, false),
                Arguments.of("Outer$$Inner", "Inner", "Outer$", false, false, true),
                Arguments.of("$Outer$Inner", "Inner", "$Outer", false, false, true),
                Arguments.of("Outer$", "", "Outer", true, false, false),
                Arguments.of("$$", "", "$", true, false, true),
                Arguments.of("Outer#Middle!Inner", "Inner", "Outer$Middle", false, true, false),
                Arguments.of("Outer\u0000Middle Inner", "Inner", "Outer$Middle", false, true, false),
                Arguments.of("Outer$1a$Inner", "Inner", "Outer$1a", false, true, false),
                Arguments.of("Outer$\u0661$Inner", "Inner", "Outer$\u0661", false, false, true),
                Arguments.of("Outer$\u0661", "\u0661", "Outer", true, false, false),
                Arguments.of("\u5916\u5074$\u4e2d\u9593$\u5185\u5074", "\u5185\u5074", "\u5916\u5074$\u4e2d\u9593", false, true, false),
                Arguments.of("Outer%Middle$Inner", "Inner", "Outer%Middle", false, true, false));
    }

    @ParameterizedTest
    @MethodSource("explicit")
    void testExplicitClassTupleParsing(final String c, final String c2, final String n, final String expectedSimpleClassName,
            final String expectedOuterClass, final boolean anonymous, final boolean member, final boolean outerAnonymous) {
        final IcTuple tuple = new IcTuple(c, IcTuple.NESTED_CLASS_FLAG, c2, n, 7, 11, 13, 17);
        assertEquals(expectedSimpleClassName, tuple.simpleClassName());
        assertEquals(expectedOuterClass, tuple.outerClassString());
        assertEquals(anonymous, tuple.isAnonymous());
        assertEquals(member, tuple.isMember());
        assertEquals(outerAnonymous, tuple.outerIsAnonymous());
        assertEquals(c2 == null ? -1 : 11, tuple.outerClassIndex());
        assertEquals(n == null ? -1 : 13, tuple.simpleClassNameIndex());
        assertEquals(c2 == null || n == null, tuple.predicted());
        assertEquals(c2 == null || n == null ? 7 : -1, tuple.thisClassIndex());
        assertEquals(17, tuple.getTupleIndex());
    }

    /**
     * Checks that the explicit nested-class flag controls membership for an anonymous inner class.
     *
     * @param flags The tuple flags.
     */
    @ParameterizedTest
    @ValueSource(ints = { 0, IcTuple.NESTED_CLASS_FLAG })
    void testExplicitAnonymousClassMembership(final int flags) {
        final IcTuple tuple = new IcTuple("Outer$1$2", flags, "NamedOuter", "7", 7, 11, 13, 17);
        assertEquals("NamedOuter", tuple.outerClassString());
        assertEquals("7", tuple.simpleClassName());
        assertTrue(tuple.isAnonymous());
        assertEquals(flags != 0, tuple.isMember());
        assertFalse(tuple.outerIsAnonymous());
        assertFalse(tuple.predicted());
        assertEquals(11, tuple.outerClassIndex());
        assertEquals(13, tuple.simpleClassNameIndex());
    }

    /**
     * Checks reconstruction when the inner name is much longer than the outer name.
     */
    @Test
    void testLongSimpleClassName() {
        final String simpleName = StringUtils.repeat('a', 1_000_000);
        final IcTuple tuple = new IcTuple("Outer$" + simpleName, 0, null, null, -1, -1, -1, -1);
        assertEquals("Outer", tuple.outerClassString());
        assertEquals(simpleName, tuple.simpleClassName());
        assertFalse(tuple.isAnonymous());
        assertTrue(tuple.isMember());
        assertFalse(tuple.outerIsAnonymous());
    }

    /**
     * Guards against quadratic reconstruction with both empty and nonempty components.
     *
     * @param component The repeated name component, including its separator.
     */
    @ParameterizedTest
    @ValueSource(strings = { "$", "a#" })
    void testManyNameComponents(final String component) {
        final String prefix = StringUtils.repeat(component, 1_000_000);
        final String expectedOuter = prefix.substring(0, prefix.length() - 1).replace('#', '$');
        final IcTuple tuple = assertTimeoutPreemptively(Duration.ofSeconds(10),
                () -> new IcTuple(prefix + "Inner", 0, null, null, 7, -1, -1, 17));
        assertEquals(expectedOuter, tuple.outerClassString());
        assertEquals("Inner", tuple.simpleClassName());
        assertFalse(tuple.isAnonymous());
        assertEquals(!"$".equals(component), tuple.isMember());
        assertEquals("$".equals(component), tuple.outerIsAnonymous());
    }

    @ParameterizedTest
    @MethodSource("predicted")
    void testPredictedClassTupleParsing(final String c, final String expectedSimpleClass, final String expectedOuterClass,
            final boolean anonymous, final boolean member, final boolean outerAnonymous) {
        final IcTuple tuple = new IcTuple(c, 0, null, null, 7, -1, -1, 17);
        assertEquals(expectedSimpleClass, tuple.simpleClassName());
        assertEquals(expectedOuterClass, tuple.outerClassString());
        assertEquals(anonymous, tuple.isAnonymous());
        assertEquals(member, tuple.isMember());
        assertEquals(outerAnonymous, tuple.outerIsAnonymous());
        assertEquals(-1, tuple.outerClassIndex());
        assertEquals(-1, tuple.simpleClassNameIndex());
        assertTrue(tuple.predicted());
        assertEquals(7, tuple.thisClassIndex());
        assertEquals(c, tuple.thisClassString());
        assertEquals(17, tuple.getTupleIndex());
    }

    /**
     * Checks the early return when there are no separators from which to infer names.
     *
     * @param name The class name.
     */
    @ParameterizedTest
    @ValueSource(strings = { "", "TopLevel" })
    void testWithoutSeparators(final String name) {
        final IcTuple predicted = new IcTuple(name, 0, null, null, 7, -1, -1, 17);
        assertNull(predicted.outerClassString());
        assertNull(predicted.simpleClassName());
        assertFalse(predicted.isAnonymous());
        assertTrue(predicted.isMember());
        assertFalse(predicted.outerIsAnonymous());
        final IcTuple explicit = new IcTuple(name, IcTuple.NESTED_CLASS_FLAG, "Outer", "Inner", 7, 11, 13, 17);
        assertEquals("Outer", explicit.outerClassString());
        assertEquals("Inner", explicit.simpleClassName());
    }
}
