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
package org.apache.commons.compress.compressors;

import org.apache.commons.io.build.AbstractStreamBuilder;

/**
 * Base class for compressor stream builders.
 *
 * @param <T> The type of compressor stream to build.
 * @param <B> The type of the concrete builder subclass.
 * @since 1.29.0
 */
public abstract class AbstractCompressorBuilder<T, B extends AbstractCompressorBuilder<T, B>> extends AbstractStreamBuilder<T, B> {

    private int memoryLimitKiB = -1;

    /**
     * Constructs a new instance.
     */
    protected AbstractCompressorBuilder() {
        // empty
    }

    /**
     * Gets the memory limit in kibibytes (KiB).
     *
     * @return The memory limit in kibibytes, or {@code -1} for no configured limit.
     */
    public int getMemoryLimitKiB() {
        return memoryLimitKiB;
    }

    /**
     * Sets the memory limit in kibibytes (KiB).
     *
     * <p>
     * The default and the memory covered by this setting depend on the compressor implementation. The base builder's no-argument constructor uses
     * {@code -1}, meaning no configured limit. See the concrete builder for details.
     * </p>
     *
     * @param memoryLimitKiB The memory limit in kibibytes, or {@code -1} for no configured limit.
     * @return {@code this} instance.
     */
    public B setMemoryLimitKiB(final int memoryLimitKiB) {
        this.memoryLimitKiB = memoryLimitKiB;
        return asThis();
    }
}
