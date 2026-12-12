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

import org.apache.commons.io.build.AbstractStreamBuilder;

/**
 * Base class for archive and compressor builders.
 *
 * <p>
 * Memory-limit defaults, enforcement, and the interpretation of negative values depend on the concrete implementation. Some implementations do not support
 * memory limits. See the concrete builder for details.
 * </p>
 *
 * @param <T> The type of instance to build.
 * @param <B> The type of the concrete builder subclass.
 * @since 1.29.0
 */
public abstract class AbstractCompressBuilder<T, B extends AbstractCompressBuilder<T, B>> extends AbstractStreamBuilder<T, B> {

    private int memoryLimitKiB = -1;

    /**
     * Constructs a new instance.
     */
    protected AbstractCompressBuilder() {
        // empty
    }

    /**
     * Gets the memory limit in kibibytes (KiB).
     *
     * @return The memory limit in kibibytes. The interpretation of negative values depends on the concrete implementation.
     */
    public int getMemoryLimitKiB() {
        return memoryLimitKiB;
    }

    /**
     * Sets the memory limit in kilobytes (kB).
     *
     * <p>
     * Converts kilobytes (1,000 bytes) to kibibytes (1,024 bytes), rounding toward zero, and calls {@link #setMemoryLimitKiB(int)}. Negative values undergo the
     * same conversion; for example, {@code -1} kilobyte becomes {@code 0} kibibytes. Use {@link #setMemoryLimitKiB(int)} to set a negative value directly.
     * </p>
     *
     * @param memoryLimitKb The memory limit in kilobytes.
     * @return {@code this} instance.
     */
    public B setMemoryLimitKb(final int memoryLimitKb) {
        return setMemoryLimitKiB((int) (memoryLimitKb * 1000L / 1024));
    }

    /**
     * Sets the memory limit in kibibytes (KiB).
     *
     * <p>
     * The default and the memory covered by this setting depend on the concrete implementation. The base builder's no-argument constructor uses
     * {@code -1}. Whether a negative value means no configured limit depends on the concrete implementation. See the concrete builder for details.
     * </p>
     *
     * @param memoryLimitKiB The memory limit in kibibytes.
     * @return {@code this} instance.
     */
    public B setMemoryLimitKiB(final int memoryLimitKiB) {
        this.memoryLimitKiB = memoryLimitKiB;
        return asThis();
    }
}
