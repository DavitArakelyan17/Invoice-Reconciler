package com.example.reconciler.engine.normalize;

import java.text.Normalizer;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Cleans bank reference text and checks whether it mentions a given invoice number.
 * Invoice numbers are compared in a "canonical key" form: upper-case letters and digits only,
 * so "INV-2026-0042", "inv 2026/0042" and "INV20260042" are all the same key.
 */
public final class ReferenceNormalizer {

    /** How strongly a reference points at an invoice number. */
    public enum Mention { EXACT, NUMERIC_CORE, NONE }

    private static final Pattern COMBINING_MARKS = Pattern.compile("\\p{M}+");
    private static final Pattern NON_ALNUM = Pattern.compile("[^A-Z0-9]+");
    private static final Pattern NOT_DIGIT = Pattern.compile("[^0-9]");
    /** Invoice numbers whose digit part is shorter than this are too weak to count as evidence (e.g. "42" appears everywhere); the engine then relies on other signals. */
    public static final int MIN_NUMERIC_CORE_LENGTH = 4;

    /** Human-readable cleaned reference (upper-case, single spaces), kept for display and token work. */
    public String normalize(String reference) {
        return NON_ALNUM.matcher(upper(reference)).replaceAll(" ").trim();
    }

    /** Letters+digits only, upper-case. "INV-2026-0042" -> "INV20260042". */
    public String canonicalKey(String text) {
        return NON_ALNUM.matcher(upper(text)).replaceAll("");
    }

    /**
     * Does the reference mention this invoice number?
     *  EXACT        - the full canonical key (letters+digits) appears not embedded in a longer digit run
     *  NUMERIC_CORE - only the digits of the invoice number appear (user typed "invoice 2026 0042"), core length >= 4
     *  NONE         - no mention
     * Substring hits inside longer digit runs are rejected ("...202600421" must not match 20260042).
     */
    public Mention mentions(String reference, String invoiceNo) {
        String ref = canonicalKey(reference);
        String key = canonicalKey(invoiceNo);
        String core = NOT_DIGIT.matcher(key).replaceAll("");
        // Invoice numbers with fewer than MIN digits (e.g. "42") are too common to be evidence at all.
        if (ref.isEmpty() || key.isEmpty() || core.length() < MIN_NUMERIC_CORE_LENGTH) {
            return Mention.NONE;
        }
        if (containsAsWholeDigitRun(ref, key)) {
            return Mention.EXACT;
        }
        if (containsAsWholeDigitRun(ref, core)) {
            return Mention.NUMERIC_CORE;
        }
        return Mention.NONE;
    }

    /** Digits of an invoice number ("INV-2026-0042" -> "20260042"); basis for near-match rules in M6. */
    public String numericCore(String invoiceNo) {
        return NOT_DIGIT.matcher(canonicalKey(invoiceNo)).replaceAll("");
    }

    /** True if needle occurs in haystack and is not part of a longer digit run (a digit directly before or after disqualifies the hit). Letters before are allowed ("PAYINV2026...") . */
    private static boolean containsAsWholeDigitRun(String haystack, String needle) {
        int from = 0;
        while (true) {
            int i = haystack.indexOf(needle, from);
            if (i < 0) {
                return false;
            }
            int end = i + needle.length();
            boolean digitBefore = i > 0 && Character.isDigit(haystack.charAt(i - 1));
            boolean digitAfter = end < haystack.length() && Character.isDigit(haystack.charAt(end));
            if (!digitBefore && !digitAfter) {
                return true;
            }
            from = i + 1;
        }
    }

    private static String upper(String s) {
        if (s == null) {
            return "";
        }
        String n = Normalizer.normalize(s, Normalizer.Form.NFKD);
        return COMBINING_MARKS.matcher(n).replaceAll("").toUpperCase(Locale.ROOT);
    }
}
