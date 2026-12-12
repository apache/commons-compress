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

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.Iterator;
import java.util.List;

import org.apache.commons.compress.harmony.pack200.Pack200Exception;
import org.apache.commons.compress.harmony.unpack200.bytecode.AnnotationDefaultAttribute;
import org.apache.commons.compress.harmony.unpack200.bytecode.AnnotationsAttribute.Annotation;
import org.apache.commons.compress.harmony.unpack200.bytecode.AnnotationsAttribute.ElementValue;
import org.apache.commons.compress.harmony.unpack200.bytecode.Attribute;
import org.apache.commons.compress.harmony.unpack200.bytecode.CPDouble;
import org.apache.commons.compress.harmony.unpack200.bytecode.CPFloat;
import org.apache.commons.compress.harmony.unpack200.bytecode.CPInteger;
import org.apache.commons.compress.harmony.unpack200.bytecode.CPLong;
import org.apache.commons.compress.harmony.unpack200.bytecode.CPUTF8;
import org.apache.commons.compress.harmony.unpack200.bytecode.RuntimeVisibleorInvisibleAnnotationsAttribute;
import org.apache.commons.compress.harmony.unpack200.bytecode.RuntimeVisibleorInvisibleParameterAnnotationsAttribute;
import org.apache.commons.compress.harmony.unpack200.bytecode.RuntimeVisibleorInvisibleParameterAnnotationsAttribute.ParameterAnnotation;

/**
 * A group of metadata bands, such as class_RVA_bands, method_AD_bands etc.
 *
 * @see <a href="https://docs.oracle.com/en/java/javase/13/docs/specs/pack-spec.html">Pack200: A Packed Class Deployment Format For Java Applications</a>
 */
public class MetadataBandGroup {

    /**
     * A partially populated array or annotation, kept on the heap instead of the call stack.
     */
    private static final class PendingValues {
        private final ElementValue[] values;
        private final CPUTF8[] names;
        private final Iterator<CPUTF8> namesIterator;
        private int index;

        private PendingValues(final ElementValue[] values, final CPUTF8[] names, final Iterator<CPUTF8> namesIterator) {
            this.values = values;
            this.names = names;
            this.namesIterator = namesIterator;
        }
    }

    /** Size in bytes of an {@link ElementValue} instance: header, Object, int, int. */
    private static final int ELEMENT_VALUE_BYTES = 8 + 8 + Integer.BYTES + Integer.BYTES;

    private static CPUTF8 rvaUTF8;
    private static CPUTF8 riaUTF8;

    private static CPUTF8 rvpaUTF8;
    private static CPUTF8 ripaUTF8;

    /**
     * Sets the RIA attribute name.
     *
     * @param cpUTF8Value The attribute name.
     */
    public static void setRiaAttributeName(final CPUTF8 cpUTF8Value) {
        riaUTF8 = cpUTF8Value;
    }

    /**
     * Sets the RIPA attribute name.
     *
     * @param cpUTF8Value The attribute name.
     */
    public static void setRipaAttributeName(final CPUTF8 cpUTF8Value) {
        ripaUTF8 = cpUTF8Value;
    }

    /**
     * Sets the RVA attribute name.
     *
     * @param cpUTF8Value The attribute name.
     */
    public static void setRvaAttributeName(final CPUTF8 cpUTF8Value) {
        rvaUTF8 = cpUTF8Value;
    }

    /**
     * Sets the RVPA attribute name.
     *
     * @param cpUTF8Value The attribute name.
     */
    public static void setRvpaAttributeName(final CPUTF8 cpUTF8Value) {
        rvpaUTF8 = cpUTF8Value;
    }

    private final String type;

    private final CpBands cpBands;

    private List<Attribute> attributes;

    /**
     * Parameter number of annotations.
     */
    public int[] param_NB;

    /**
     * Annotation counts.
     */
    public int[] anno_N;

    /**
     * Annotation types.
     */
    public CPUTF8[][] type_RS;

    /**
     * Annotation pair counts.
     */
    public int[][] pair_N;

    /**
     * Annotation pair names.
     */
    public CPUTF8[] name_RU;

    /**
     * Annotation value tags.
     */
    public int[] T;

    /**
     * Integer constant values.
     */
    public CPInteger[] caseI_KI;

    /**
     * Double constant values.
     */
    public CPDouble[] caseD_KD;

    /**
     * Float constant values.
     */
    public CPFloat[] caseF_KF;

    /**
     * Long constant values.
     */
    public CPLong[] caseJ_KJ;

    /**
     * Class constant values.
     */
    public CPUTF8[] casec_RS;

    /**
     * Enum type values.
     */
    public String[] caseet_RS;

    /**
     * Enum constant values.
     */
    public String[] caseec_RU;

    /**
     * String constant values.
     */
    public CPUTF8[] cases_RU;

    /**
     * Array element counts.
     */
    public int[] casearray_N;

    /**
     * Nested annotation types.
     */
    public CPUTF8[] nesttype_RS;

    /**
     * Nested annotation pair counts.
     */
    public int[] nestpair_N;

    /**
     * Nested annotation pair names.
     */
    public CPUTF8[] nestname_RU;

    private int caseI_KI_Index;

    private int caseD_KD_Index;

    private int caseF_KF_Index;

    private int caseJ_KJ_Index;

    private int casec_RS_Index;

    private int caseet_RS_Index;

    private int caseec_RU_Index;

    private int cases_RU_Index;

    private int casearray_N_Index;

    private int T_index;

    private int nesttype_RS_Index;

    private int nestpair_N_Index;

    private Iterator<CPUTF8> nestname_RU_Iterator;

    private int anno_N_Index;

    private int pair_N_Index;

    /**
     * Constructs a new MetadataBandGroup.
     *
     * @param type The metadata type.
     * @param cpBands The constant pool bands.
     */
    public MetadataBandGroup(final String type, final CpBands cpBands) {
        this.type = type;
        this.cpBands = cpBands;
    }

    /**
     * Gets a new Annotation.
     *
     * @param type          Type.
     * @param pairCount     Number of element name and value pairs in the new annotation.
     * @param namesIterator Iterates names to create pairs.
     * @return The annotation with all nested values populated.
     * @throws Pack200Exception Thrown on a format error.
     */
    private Annotation getAnnotation(final CPUTF8 type, final int pairCount, final Iterator<CPUTF8> namesIterator) throws Pack200Exception {
        final ElementValue[] elementValues = newElementValues(pairCount, 0);
        final CPUTF8[] elementNames = new CPUTF8[pairCount];
        readElementValues(elementValues, elementNames, namesIterator);
        return new Annotation(pairCount, type, elementNames, elementValues);
    }

    private Attribute getAttribute(final int numAnnotations, final CPUTF8[] types, final int[] pairCounts, final Iterator<CPUTF8> namesIterator)
            throws Pack200Exception {
        final Annotation[] annotations = new Annotation[numAnnotations];
        for (int i = 0; i < annotations.length; i++) {
            annotations[i] = getAnnotation(types[i], pairCounts[i], namesIterator);
        }
        return new RuntimeVisibleorInvisibleAnnotationsAttribute(type.equals("RVA") ? rvaUTF8 : riaUTF8, annotations);
    }

    /**
     * Gets the attributes.
     *
     * @return The attributes.
     * @throws Pack200Exception if a Pack200 error occurs.
     */
    public List<Attribute> getAttributes() throws Pack200Exception {
        // TODO: Optimize iterators!
        if (attributes == null) {
            final List<Attribute> parsedAttributes = new ArrayList<>();
            T_index = 0;
            caseI_KI_Index = 0;
            caseD_KD_Index = 0;
            caseF_KF_Index = 0;
            caseJ_KJ_Index = 0;
            casec_RS_Index = 0;
            caseet_RS_Index = 0;
            caseec_RU_Index = 0;
            cases_RU_Index = 0;
            casearray_N_Index = 0;
            nesttype_RS_Index = 0;
            nestpair_N_Index = 0;
            nestname_RU_Iterator = nestname_RU == null ? null : Arrays.asList(nestname_RU).iterator();
            if (name_RU != null) {
                final Iterator<CPUTF8> name_RU_Iterator = Arrays.asList(name_RU).iterator();
                if (type.equals("RVA") || type.equals("RIA")) {
                    for (int i = 0; i < anno_N.length; i++) {
                        parsedAttributes.add(getAttribute(anno_N[i], type_RS[i], pair_N[i], name_RU_Iterator));
                    }
                } else if (type.equals("RVPA") || type.equals("RIPA")) {
                    anno_N_Index = 0;
                    pair_N_Index = 0;
                    for (final int element : param_NB) {
                        parsedAttributes.add(getParameterAttribute(element, name_RU_Iterator));
                    }
                }
            } else if (type.equals("AD")) {
                while (T_index < T.length) {
                    final ElementValue[] value = newElementValues(1, 0);
                    readElementValues(value, null, null);
                    parsedAttributes.add(new AnnotationDefaultAttribute(value[0]));
                }
            }
            attributes = parsedAttributes;
        }
        return attributes;
    }

    private Attribute getParameterAttribute(final int numParameters, final Iterator<CPUTF8> namesIterator) throws Pack200Exception {
        final ParameterAnnotation[] parameterAnnotations = new ParameterAnnotation[numParameters];
        for (int i = 0; i < numParameters; i++) {
            final int numAnnotations = anno_N[anno_N_Index++];
            final int[] pairCounts = pair_N[pair_N_Index++];
            final Annotation[] annotations = new Annotation[numAnnotations];
            for (int j = 0; j < annotations.length; j++) {
                annotations[j] = getAnnotation(type_RS[anno_N_Index - 1][j], pairCounts[j], namesIterator);
            }
            parameterAnnotations[i] = new ParameterAnnotation(annotations);
        }
        return new RuntimeVisibleorInvisibleParameterAnnotationsAttribute(type.equals("RVPA") ? rvpaUTF8 : ripaUTF8, parameterAnnotations);
    }

    /**
     * Gets the next scalar value from the band selected by its tag.
     *
     * @param t The element value tag.
     * @return The scalar value, or null for an unknown tag.
     */
    private Object getScalarValue(final int t) {
        switch (t) {
        case 'B':
        case 'C':
        case 'I':
        case 'S':
        case 'Z':
            return caseI_KI[caseI_KI_Index++];
        case 'D':
            return caseD_KD[caseD_KD_Index++];
        case 'F':
            return caseF_KF[caseF_KF_Index++];
        case 'J':
            return caseJ_KJ[caseJ_KJ_Index++];
        case 'c':
            return casec_RS[casec_RS_Index++];
        case 'e':
            // TODO: check this - it may not work if the first string already
            // has a colon in it
            final String enumString = caseet_RS[caseet_RS_Index++] + ":" + caseec_RU[caseec_RU_Index++];
            return cpBands.cpNameAndTypeValue(enumString);
        case 's':
            return cases_RU[cases_RU_Index++];
        }
        return null;
    }

    /**
     * Allocates element values only if enough tags remain for them and all pending siblings.
     *
     * @param count Number of values.
     * @param pendingCount Number of unpopulated values already allocated in enclosing containers.
     * @return The unpopulated values.
     * @throws Pack200Exception if the count is invalid or the allocation is too large.
     */
    private ElementValue[] newElementValues(final int count, final int pendingCount) throws Pack200Exception {
        if (count < 0 || count > T.length - T_index - pendingCount) {
            throw new Pack200Exception("Invalid annotation element value count: %,d", count);
        }
        return new ElementValue[Pack200Exception.checkObjectArray(count, ELEMENT_VALUE_BYTES)];
    }

    /**
     * Populates element values in band order without recursive calls.
     *
     * <p>
     * Each pending frame holds one array or annotation and its next child. This avoids a fixed nesting limit and uses auxiliary storage proportional to nesting
     * depth, while preserving the interleaving of nested annotation names and values. All pending children must fit in the remaining tags, so malformed nested
     * counts cannot cause allocations quadratic in the number of tags.
     * </p>
     *
     * @param values The values to populate.
     * @param names The annotation element names to populate, or null for an array.
     * @param namesIterator The source of annotation element names, or null for an array.
     * @throws Pack200Exception if the metadata is incomplete or an allocation is too large.
     */
    private void readElementValues(final ElementValue[] values, final CPUTF8[] names, final Iterator<CPUTF8> namesIterator) throws Pack200Exception {
        final Deque<PendingValues> pending = new ArrayDeque<>();
        pending.push(new PendingValues(values, names, namesIterator));
        int pendingCount = values.length;
        while (!pending.isEmpty()) {
            final PendingValues current = pending.peek();
            if (current.index == current.values.length) {
                pending.pop();
                continue;
            }
            if (T_index >= T.length) {
                throw new Pack200Exception("Missing annotation element value tag");
            }
            final int index = current.index++;
            pendingCount--;
            if (current.names != null) {
                if (current.namesIterator == null || !current.namesIterator.hasNext()) {
                    throw new Pack200Exception("Missing annotation element name");
                }
                current.names[index] = current.namesIterator.next();
            }
            final int tag = T[T_index++];
            if (tag == '[') {
                final ElementValue[] children = newElementValues(casearray_N[casearray_N_Index++], pendingCount);
                pendingCount += children.length;
                current.values[index] = new ElementValue(tag, children);
                pending.push(new PendingValues(children, null, null));
            } else if (tag == '@') {
                final CPUTF8 annotationType = nesttype_RS[nesttype_RS_Index++];
                final int pairCount = nestpair_N[nestpair_N_Index++];
                final ElementValue[] children = newElementValues(pairCount, pendingCount);
                pendingCount += children.length;
                final CPUTF8[] childNames = new CPUTF8[pairCount];
                current.values[index] = new ElementValue(tag, new Annotation(pairCount, annotationType, childNames, children));
                pending.push(new PendingValues(children, childNames, nestname_RU_Iterator));
            } else {
                current.values[index] = new ElementValue(tag, getScalarValue(tag));
            }
        }
    }

}
