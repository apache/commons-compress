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
package org.apache.commons.compress.harmony.unpack200.bytecode;

import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

import org.apache.commons.compress.harmony.pack200.Pack200Exception;

/**
 * Abstracts Annotations attributes.
 *
 * @see <a href="https://docs.oracle.com/en/java/javase/13/docs/specs/pack-spec.html">Pack200: A Packed Class Deployment Format For Java Applications</a>
 */
public abstract class AnnotationsAttribute extends Attribute {

    /**
     * Represents the annotation structure for class file attributes.
     */
    public static class Annotation {

        private final int numPairs;
        private final CPUTF8[] elementNames;
        private final ElementValue[] elementValues;
        private final CPUTF8 type;

        // Resolved values
        private int typeIndex;
        private int[] nameIndexes;

        /**
         * Constructs a new instance.
         *
         * @param numPairs      Number of pairs, matches the lengths of {@code elementNames} and {@code elementValues}.
         * @param type          Type.
         * @param elementNames  Element names.
         * @param elementValues Element values.
         */
        public Annotation(final int numPairs, final CPUTF8 type, final CPUTF8[] elementNames, final ElementValue[] elementValues) {
            this.numPairs = numPairs;
            this.type = type;
            this.elementNames = elementNames;
            this.elementValues = elementValues;
        }

        /**
         * Gets a list of class file entries.
         *
         * @return A list of class file entries.
         */
        public List<Object> getClassFileEntries() {
            return AnnotationsAttribute.getClassFileEntries(this);
        }

        /**
         * Gets the encoded length of this annotation, including its type and element name indexes.
         *
         * @return The encoded length in bytes.
         */
        public int getLength() {
            return AnnotationsAttribute.getLength(this);
        }

        /**
         * Resolves this instance against a given pool.
         *
         * @param pool A class constant pool.
         */
        public void resolve(final ClassConstantPool pool) {
            AnnotationsAttribute.resolve(this, pool);
        }

        /**
         * Writes this instance to the given output stream.
         *
         * @param dos The output stream.
         * @throws IOException if an I/O error occurs.
         */
        public void writeBody(final DataOutputStream dos) throws IOException {
            AnnotationsAttribute.writeBody(this, dos);
        }
    }

    /**
     * Pairs a tag and value.
     */
    public static class ElementValue {

        private final Object value;
        private final int tag;

        // resolved value index if it's a constant
        private int constantValueIndex = -1;

        /**
         * Constructs a new instance.
         *
         * @param tag A tag.
         * @param value A value.
         */
        public ElementValue(final int tag, final Object value) {
            this.tag = tag;
            this.value = value;
        }

        /**
         * Gets a list of class file entries.
         *
         * @return A list of class file entries.
         */
        public List<Object> getClassFileEntries() {
            return AnnotationsAttribute.getClassFileEntries(this);
        }

        /**
         * Gets the encoded length of this element value, including its tag and any nested values.
         *
         * @return The encoded length in bytes.
         */
        public int getLength() {
            return AnnotationsAttribute.getLength(this);
        }

        /**
         * Resolves this instance against a given pool.
         *
         * @param pool A class constant pool.
         */
        public void resolve(final ClassConstantPool pool) {
            AnnotationsAttribute.resolve(this, pool);
        }

        /**
         * Writes this instance to the given output stream.
         *
         * @param dos The output stream.
         * @throws IOException if an I/O error occurs.
         */
        public void writeBody(final DataOutputStream dos) throws IOException {
            AnnotationsAttribute.writeBody(this, dos);
        }
    }

    /**
     * Visits built-in annotation nodes without making recursive calls.
     *
     * @param <E> The visitor's exception type.
     */
    private interface Visitor<E extends Exception> {

        /**
         * Visits an annotation after its pairs.
         *
         * @param annotation The annotation.
         * @throws E if the visitor fails.
         */
        default void endAnnotation(final Annotation annotation) throws E {
            // No action by default.
        }

        /**
         * Visits an annotation before its pairs.
         *
         * @param annotation The annotation.
         * @throws E if the visitor fails.
         */
        default void visitAnnotation(final Annotation annotation) throws E {
            // No action by default.
        }

        /**
         * Visits an element name before its value.
         *
         * @param annotation The containing annotation.
         * @param index The pair index.
         * @throws E if the visitor fails.
         */
        default void visitPair(final Annotation annotation, final int index) throws E {
            // No action by default.
        }

        /**
         * Dispatches the operation to a subclass's public method instead of bypassing its overrides.
         *
         * @param node An annotation or element value subclass.
         * @throws E if the visitor fails.
         */
        void visitSubclass(Object node) throws E;

        /**
         * Visits a value before its children.
         *
         * @param value The value.
         * @return Whether to visit the array or annotation stored in this value.
         * @throws E if the visitor fails.
         */
        boolean visitValue(ElementValue value) throws E;
    }

    /**
     * The next child of an array or annotation in a depth-first traversal.
     */
    private static final class Frame {
        private final Annotation annotation;
        private final ElementValue[] values;
        private int index;

        private Frame(final Annotation annotation, final ElementValue[] values) {
            this.annotation = annotation;
            this.values = values;
        }
    }

    /**
     * Counts encoded bytes without constructing intermediate lists or recursing.
     */
    private static final class LengthVisitor implements Visitor<RuntimeException> {
        private int length;

        @Override
        public void visitAnnotation(final Annotation annotation) {
            length += 4 + 2 * annotation.numPairs;
        }

        @Override
        public void visitSubclass(final Object node) {
            length += node instanceof Annotation ? ((Annotation) node).getLength() : ((ElementValue) node).getLength();
        }

        @Override
        public boolean visitValue(final ElementValue value) {
            switch (value.tag) {
            case 'B':
            case 'C':
            case 'D':
            case 'F':
            case 'I':
            case 'J':
            case 'S':
            case 'Z':
            case 'c':
            case 's':
                length += 3;
                return false;
            case 'e':
                length += 5;
                return false;
            case '[':
                length += 3;
                return true;
            case '@':
                length++;
                return true;
            default:
                return false;
            }
        }
    }

    /**
     * Collects constant pool entries in their original order in a single list.
     *
     * @param root An annotation or element value.
     * @return The constant pool entries, including duplicates.
     */
    private static List<Object> getClassFileEntries(final Object root) {
        final List<Object> entries = new ArrayList<>();
        walk(root, new Visitor<RuntimeException>() {
            @Override
            public void endAnnotation(final Annotation annotation) {
                entries.add(annotation.type);
            }

            @Override
            public void visitPair(final Annotation annotation, final int index) {
                entries.add(annotation.elementNames[index]);
            }

            @Override
            public void visitSubclass(final Object node) {
                entries.addAll(node instanceof Annotation ? ((Annotation) node).getClassFileEntries() : ((ElementValue) node).getClassFileEntries());
            }

            @Override
            public boolean visitValue(final ElementValue element) {
                final Object value = element.value;
                if (value instanceof CPNameAndType) {
                    // An enum contributes its name and descriptor, not the CPNameAndType itself.
                    entries.add(((CPNameAndType) value).name);
                    entries.add(((CPNameAndType) value).descriptor);
                } else if (value instanceof ClassFileEntry) {
                    entries.add(value);
                }
                return value instanceof ElementValue[] || value instanceof Annotation;
            }
        });
        return entries;
    }

    /**
     * Computes the encoded length of an annotation or element value.
     *
     * @param root An annotation or element value.
     * @return The encoded length.
     */
    private static int getLength(final Object root) {
        final LengthVisitor visitor = new LengthVisitor();
        walk(root, visitor);
        return visitor.length;
    }

    /**
     * Resolves all constants in an annotation or element value.
     *
     * @param root An annotation or element value.
     * @param pool The constant pool.
     */
    private static void resolve(final Object root, final ClassConstantPool pool) {
        walk(root, new Visitor<RuntimeException>() {
            @Override
            public void visitAnnotation(final Annotation annotation) {
                annotation.type.resolve(pool);
                annotation.typeIndex = pool.indexOf(annotation.type);
                annotation.nameIndexes = new int[annotation.numPairs];
            }

            @Override
            public void visitPair(final Annotation annotation, final int index) {
                annotation.elementNames[index].resolve(pool);
                annotation.nameIndexes[index] = pool.indexOf(annotation.elementNames[index]);
            }

            @Override
            public void visitSubclass(final Object node) {
                if (node instanceof Annotation) {
                    ((Annotation) node).resolve(pool);
                } else {
                    ((ElementValue) node).resolve(pool);
                }
            }

            @Override
            public boolean visitValue(final ElementValue element) {
                final Object value = element.value;
                if (value instanceof CPConstant || value instanceof CPClass || value instanceof CPUTF8) {
                    final ClassFileEntry entry = (ClassFileEntry) value;
                    entry.resolve(pool);
                    element.constantValueIndex = pool.indexOf(entry);
                } else if (value instanceof CPNameAndType) {
                    ((CPNameAndType) value).resolve(pool);
                }
                return value instanceof Annotation || value instanceof ElementValue[];
            }
        });
    }

    /**
     * Walks an annotation tree in depth-first order using one frame per nesting level.
     *
     * <p>
     * Both construction and every subsequent walk must avoid recursive calls: valid class files can contain deeply nested annotations. Keeping only the next
     * child in each frame also avoids copying all pending siblings or repeatedly concatenating descendant lists.
     * </p>
     *
     * <p>
     * Metadata parsing constructs the built-in node types. User-supplied subclasses retain virtual dispatch; their implementations control their own traversal.
     * The root is processed directly so that overrides can safely delegate to {@code super}.
     * </p>
     *
     * @param <E> The visitor's exception type.
     * @param root An annotation or element value.
     * @param visitor The operation to perform.
     * @throws E if the visitor fails.
     */
    private static <E extends Exception> void walk(final Object root, final Visitor<E> visitor) throws E {
        final Deque<Frame> pending = new ArrayDeque<>();
        if (root instanceof Annotation) {
            final Annotation annotation = (Annotation) root;
            visitor.visitAnnotation(annotation);
            pending.push(new Frame(annotation, annotation.elementValues));
        } else {
            pending.push(new Frame(null, new ElementValue[] { (ElementValue) root }));
        }
        while (!pending.isEmpty()) {
            final Frame frame = pending.peek();
            if (frame.index == frame.values.length) {
                if (frame.annotation != null) {
                    visitor.endAnnotation(frame.annotation);
                }
                pending.pop();
                continue;
            }
            final int index = frame.index++;
            if (frame.annotation != null) {
                visitor.visitPair(frame.annotation, index);
            }
            final ElementValue value = frame.values[index];
            if (value != root && value.getClass() != ElementValue.class) {
                visitor.visitSubclass(value);
            } else if (visitor.visitValue(value)) {
                if (value.value instanceof Annotation) {
                    final Annotation annotation = (Annotation) value.value;
                    if (annotation.getClass() != Annotation.class) {
                        visitor.visitSubclass(annotation);
                    } else {
                        visitor.visitAnnotation(annotation);
                        pending.push(new Frame(annotation, annotation.elementValues));
                    }
                } else {
                    pending.push(new Frame(null, (ElementValue[]) value.value));
                }
            }
        }
    }

    /**
     * Writes an annotation or element value, preserving the order of names and values.
     *
     * @param root An annotation or element value.
     * @param dos The output stream.
     * @throws IOException if an I/O error occurs.
     */
    private static void writeBody(final Object root, final DataOutputStream dos) throws IOException {
        walk(root, new Visitor<IOException>() {
            @Override
            public void visitAnnotation(final Annotation annotation) throws IOException {
                dos.writeShort(annotation.typeIndex);
                dos.writeShort(annotation.numPairs);
            }

            @Override
            public void visitPair(final Annotation annotation, final int index) throws IOException {
                dos.writeShort(annotation.nameIndexes[index]);
            }

            @Override
            public void visitSubclass(final Object node) throws IOException {
                if (node instanceof Annotation) {
                    ((Annotation) node).writeBody(dos);
                } else {
                    ((ElementValue) node).writeBody(dos);
                }
            }

            @Override
            public boolean visitValue(final ElementValue element) throws IOException {
                dos.writeByte(element.tag);
                if (element.constantValueIndex != -1) {
                    dos.writeShort(element.constantValueIndex);
                } else if (element.value instanceof CPNameAndType) {
                    ((CPNameAndType) element.value).writeBody(dos);
                } else if (element.value instanceof Annotation) {
                    return true;
                } else if (element.value instanceof ElementValue[]) {
                    dos.writeShort(((ElementValue[]) element.value).length);
                    return true;
                } else {
                    throw new Pack200Exception("Value is not a CPNameAndType, Annotation, or ElementValue.");
                }
                return false;
            }
        });
    }

    /**
     * Constructs a new instance for an attribute name.
     *
     * @param attributeName An attribute name.
     */
    public AnnotationsAttribute(final CPUTF8 attributeName) {
        super(attributeName);
    }

}
