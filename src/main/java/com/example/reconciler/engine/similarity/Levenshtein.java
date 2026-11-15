package com.example.reconciler.engine.similarity;

/** Edit distance (insert/delete/substitute, each cost 1). Good for short strings such as numeric references. O(n*m) time, O(min(n,m)) memory. */
public final class Levenshtein {

    private Levenshtein() {}

    public static int distance(String a, String b) {
        if (a.equals(b)) {
            return 0;
        }
        if (a.length() < b.length()) { // keep the shorter string in the inner dimension
            String t = a; a = b; b = t;
        }
        if (b.isEmpty()) {
            return a.length();
        }
        int[] prev = new int[b.length() + 1];
        int[] curr = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++) {
            prev[j] = j;
        }
        for (int i = 1; i <= a.length(); i++) {
            curr[0] = i;
            for (int j = 1; j <= b.length(); j++) {
                int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                curr[j] = Math.min(Math.min(curr[j - 1] + 1, prev[j] + 1), prev[j - 1] + cost);
            }
            int[] t = prev; prev = curr; curr = t;
        }
        return prev[b.length()];
    }

    /** 1.0 = identical, 0.0 = nothing in common. Normalised by the longer length. */
    public static double similarity(String a, String b) {
        int max = Math.max(a.length(), b.length());
        return max == 0 ? 1.0 : 1.0 - (double) distance(a, b) / max;
    }
}
