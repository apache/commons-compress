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
package org.apache.commons.compress.harmony.pack200;

import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;

/**
 * A run codec is a grouping of two nested codecs; K values are decoded from the first codec, and the remaining codes are decoded from the remaining codec. Note
 * that since this codec maintains state, the instances are not reusable.
 *
 * <p>
 * Chains of Run codecs in the remaining (B) codec are decoded iteratively. Each run must leave at least one value for its remaining codec.
 * </p>
 *
 * @see <a href="https://docs.oracle.com/en/java/javase/13/docs/specs/pack-spec.html">Pack200: A Packed Class Deployment Format For Java Applications</a>
 */
public class RunCodec extends Codec {

    private int k;
    private final Codec aCodec;
    private final Codec bCodec;
    private int last;

    /**
     * The unexhausted part of the B codec chain when decoding individual values.
     */
    private Codec currentBCodec;

    /**
     * Constructs a new RunCodec.
     *
     * @param k The number of values.
     * @param aCodec The A codec.
     * @param bCodec The B codec.
     * @throws Pack200Exception if k is not positive or codecs are null.
     */
    public RunCodec(final int k, final Codec aCodec, final Codec bCodec) throws Pack200Exception {
        if (k <= 0) {
            throw new Pack200Exception("Cannot have a RunCodec for a negative number of numbers");
        }
        this.k = k;
        this.aCodec = Pack200Exception.requireNonNull(aCodec, "aCodec");
        this.bCodec = Pack200Exception.requireNonNull(bCodec, "bCodec");
        currentBCodec = bCodec;
    }

    @Override
    public int decode(final InputStream in) throws IOException, Pack200Exception {
        return decode(in, this.last);
    }

    @Override
    public int decode(final InputStream in, final long last) throws IOException, Pack200Exception {
        if (--k >= 0) {
            final int value = aCodec.decode(in, this.last);
            this.last = k == 0 ? 0 : value;
            return normalize(value, aCodec);
        }
        // Skip exhausted runs once, retaining the delta state at the start of the next run.
        // Leave subclasses to their own decode implementation.
        while (currentBCodec.getClass() == RunCodec.class && ((RunCodec) currentBCodec).k <= 0) {
            final RunCodec run = (RunCodec) currentBCodec;
            this.last = run.last;
            currentBCodec = run.currentBCodec;
        }
        this.last = currentBCodec.decode(in, this.last);
        return normalize(this.last, currentBCodec);
    }

    @Override
    public int[] decodeInts(final int n, final InputStream in) throws IOException, Pack200Exception {
        if (n < 0) {
            throw new Pack200Exception("Cannot decode a negative number of values: %,d", n);
        }
        final int[] band = new int[Pack200Exception.checkIntArray(check(n, in))];
        int offset = 0;
        int bandLength = 0;
        RunCodec run = this;
        while (true) {
            if (run.k <= 0 || run.k >= n - offset) {
                throw new Pack200Exception("Run length %,d must be positive and less than the remaining band length %,d", run.k, n - offset);
            }
            final int[] aValues = run.aCodec.decodeInts(run.k, in);
            normalize(aValues, run.aCodec);
            System.arraycopy(aValues, 0, band, offset, run.k);
            offset += run.k;
            // Save each run's contribution before another run can reuse the same BHSD codec.
            run.lastBandLength = run.aCodec.lastBandLength;
            bandLength += run.lastBandLength;
            if (run.bCodec.getClass() == RunCodec.class) {
                run = (RunCodec) run.bCodec;
            } else {
                final int[] bValues = run.bCodec.decodeInts(n - offset, in);
                normalize(bValues, run.bCodec);
                System.arraycopy(bValues, 0, band, offset, n - offset);
                bandLength += run.bCodec.lastBandLength;
                break;
            }
        }
        // Restore the byte count for every suffix without allocating or copying a suffix-sized array per run.
        run = this;
        while (true) {
            final int aLength = run.lastBandLength;
            run.lastBandLength = bandLength;
            bandLength -= aLength;
            if (run.bCodec.getClass() != RunCodec.class) {
                break;
            }
            run = (RunCodec) run.bCodec;
        }
        return band;
    }

    @Override
    public byte[] encode(final int value) throws Pack200Exception {
        throw new Pack200Exception("Must encode entire band at once with a RunCodec");
    }

    @Override
    public byte[] encode(final int value, final int last) throws Pack200Exception {
        throw new Pack200Exception("Must encode entire band at once with a RunCodec");
    }

    /**
     * Gets the A codec.
     *
     * @return The A codec.
     */
    public Codec getACodec() {
        return aCodec;
    }

    /**
     * Gets the B codec.
     *
     * @return The B codec.
     */
    public Codec getBCodec() {
        return bCodec;
    }

    /**
     * Gets the K value.
     *
     * @return The K value.
     */
    public int getK() {
        return k;
    }

    private int normalize(final int value, final Codec codecUsed) throws Pack200Exception {
        if (codecUsed instanceof BHSDCodec) {
            return ((BHSDCodec) codecUsed).normalize(value);
        }
        return value;
    }

    private void normalize(final int[] band, final Codec codecUsed) throws Pack200Exception {
        if (codecUsed instanceof BHSDCodec) {
            final BHSDCodec bhsd = (BHSDCodec) codecUsed;
            if (bhsd.isDelta()) {
                for (int i = 0; i < band.length; i++) {
                    band[i] = bhsd.normalize(band[i]);
                }
            }
        } else if (codecUsed instanceof PopulationCodec) {
            final PopulationCodec popCodec = (PopulationCodec) codecUsed;
            final int[] favored = popCodec.getFavoured().clone();
            Arrays.sort(favored);
            for (int i = 0; i < band.length; i++) {
                final boolean favoredValue = Arrays.binarySearch(favored, band[i]) > -1;
                final Codec theCodec = favoredValue ? popCodec.getFavouredCodec() : popCodec.getUnfavouredCodec();
                if (theCodec instanceof BHSDCodec) {
                    final BHSDCodec bhsd = (BHSDCodec) theCodec;
                    if (bhsd.isDelta()) {
                        band[i] = bhsd.normalize(band[i]);
                    }
                }
            }
        }
    }

    @Override
    public String toString() {
        return "RunCodec[k=" + k + ";aCodec=" + aCodec + "bCodec=" + bCodec + "]";
    }
}
