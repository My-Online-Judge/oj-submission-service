package vn.thanhtuanle.similarity;

import java.util.Arrays;

/**
 * What a source shares with another one, by winnowing (Schleimer, Wilkerson and Aiken, 2003): the hashes of every run
 * of {@value #RUN} tokens, of which the smallest in each {@value #WINDOW} neighbours is kept. Moving a function around
 * keeps almost all of them.
 */
final class Fingerprint {

    /** Below this many tokens, solutions of an easy problem look alike by necessity. */
    static final int MIN_TOKENS = 40;
    private static final int RUN = 8;
    private static final int WINDOW = 4;

    /** Sorted, each once. */
    private final long[] hashes;

    private Fingerprint(long[] hashes) {
        this.hashes = hashes;
    }

    /** @param tokens at least {@link #MIN_TOKENS} */
    static Fingerprint of(int[] tokens) {
        long[] runs = new long[tokens.length - RUN + 1];
        for (int i = 0; i < runs.length; i++) {
            long hash = 0;
            for (int j = i; j < i + RUN; j++) {
                hash = (hash ^ tokens[j]) * 0x9E3779B97F4A7C15L;
                hash ^= hash >>> 32;
            }
            runs[i] = hash;
        }
        long[] kept = new long[runs.length - WINDOW + 1];
        for (int i = 0; i < kept.length; i++) {
            kept[i] = Arrays.stream(runs, i, i + WINDOW).min().orElseThrow();
        }
        return new Fingerprint(Arrays.stream(kept).sorted().distinct().toArray());
    }

    /** The shared part of both, 0 to 100: 100 when they hold the same runs. */
    int percentSharedWith(Fingerprint other) {
        int shared = 0;
        int i = 0;
        int j = 0;
        while (i < hashes.length && j < other.hashes.length) {
            int order = Long.compare(hashes[i], other.hashes[j]);
            if (order == 0) {
                shared++;
            }
            if (order <= 0) {
                i++;
            }
            if (order >= 0) {
                j++;
            }
        }
        return 200 * shared / (hashes.length + other.hashes.length);
    }
}
