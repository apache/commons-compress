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
package org.apache.commons.compress.archivers;

import java.io.IOException;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.Date;

/**
 * An entry of an archive.
 */
public interface ArchiveEntry {

    /**
     * Special value ({@value}) indicating that the size is unknown.
     */
    long SIZE_UNKNOWN = -1;

    /**
     * Gets the last modified date of this entry.
     *
     * @return The last modified date of this entry.
     * @since 1.1
     */
    Date getLastModifiedDate();

    /**
     * Gets the name of the entry in this archive. May refer to a file or directory or other item.
     * <p>
     * This method returns the raw name as it is stored inside of the archive.
     * </p>
     *
     * @return The name of this entry in the archive.
     */
    String getName();

    /**
     * Gets the uncompressed size of this entry. May be -1 (SIZE_UNKNOWN) if the size is unknown
     *
     * @return The uncompressed size of this entry.
     */
    long getSize();

    /**
     * Tests whether this entry refers to a directory (true).
     *
     * @return true if this entry refers to a directory.
     */
    boolean isDirectory();

    /**
     * Resolves this entry in the given parent Path.
     *
     * <p>
     * This method performs a lexical check only. It does not access the file system or validate archive link targets. Symbolic links in parent directories or
     * at the output path, and hard links, can cause extraction to affect files outside the intended directory. Callers are responsible for ensuring safe
     * extraction, including accounting for links already present in the destination.
     * </p>
     *
     * @param parentPath The {@link Path#resolve(Path)} receiver.
     * @return A resolved and normalized Path.
     * @throws IOException if the resolved and normalized path does not start with {@code parentPath}.
     * @since 1.26.0
     */
    default Path resolveIn(final Path parentPath) throws IOException {
        final String name = getName();
        final Path outputFile;
        try {
            outputFile = parentPath.resolve(name).normalize();
        } catch (final InvalidPathException e) {
            throw new ArchiveException("Invalid entry name '" + name + "'", (Throwable) e);
        }
        if (!outputFile.startsWith(parentPath)) {
            throw new ArchiveException("Zip slip '%s' + '%s' -> '%s'", parentPath, name, outputFile);
        }
        return outputFile;
    }

}
