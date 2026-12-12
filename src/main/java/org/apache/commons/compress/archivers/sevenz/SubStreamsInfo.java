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

import java.util.BitSet;

import org.apache.commons.compress.MemoryLimitException;

/**
 * Properties for non-empty files.
 */
final class SubStreamsInfo {

    /**
     * Estimates the array storage for the substream sizes, CRCs, and CRC flags, excluding object headers and alignment.
     *
     * @param totalUnpackStreams the non-negative number of substreams.
     * @return the estimated storage in bytes.
     */
    static long estimateSizeBytes(final int totalUnpackStreams) {
        return 2L * Long.BYTES * totalUnpackStreams + Long.BYTES * ((totalUnpackStreams + 63L) / 64);
    }

    /**
     * Unpacked size of each unpacked stream.
     */
    final long[] unpackSizes;

    /**
     * Whether CRC is present for each unpacked stream.
     */
    final BitSet hasCrc;

    /**
     * CRCs of unpacked streams, if present.
     */
    final long[] crcs;

    /**
     * Allocates substream metadata after checking its estimated array storage against the configured memory limit.
     *
     * @param totalUnpackStreams the non-negative number of substreams.
     * @param maxMemoryLimitKiB  the maximum estimated storage in kibibytes.
     * @throws MemoryLimitException if the estimated storage exceeds the configured limit.
     */
    SubStreamsInfo(final int totalUnpackStreams, final int maxMemoryLimitKiB) throws MemoryLimitException {
        final long memoryNeededKiB = (estimateSizeBytes(totalUnpackStreams) + 1023) / 1024;
        if (memoryNeededKiB > maxMemoryLimitKiB) {
            throw new MemoryLimitException(memoryNeededKiB, maxMemoryLimitKiB);
        }
        this.hasCrc = new BitSet(totalUnpackStreams);
        this.crcs = new long[totalUnpackStreams];
        this.unpackSizes = new long[totalUnpackStreams];
    }
}
