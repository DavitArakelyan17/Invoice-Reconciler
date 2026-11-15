package com.example.reconciler.engine.similarity;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Name similarity that ignores word order: tokens are sorted, joined, and compared with Jaro-Winkler.
 * "SMITH JOHN CONSULTING" vs "JOHN SMITH CONSULTING" scores 1.0. Inputs must already be normalised
 * (see NameNormalizer). Empty inputs score 0.0 so a missing name never "matches" anything.
 */
public final class TokenSetSimilarity {

    private TokenSetSimilarity() {}

    public static double similarity(List<String> a, List<String> b) {
        if (a.isEmpty() || b.isEmpty()) {
            return 0.0;
        }
        return JaroWinkler.similarity(sortedJoin(a), sortedJoin(b));
    }

    private static String sortedJoin(List<String> tokens) {
        List<String> copy = new ArrayList<>(tokens);
        Collections.sort(copy);
        return String.join(" ", copy);
    }
}
