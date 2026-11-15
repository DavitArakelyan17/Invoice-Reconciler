package com.example.reconciler.engine.normalize;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Turns a payer/client name into a comparison key. The original string is never modified or discarded;
 * this key is only used for matching. Steps: Unicode NFKD -> strip accents -> upper-case (Locale.ROOT)
 * -> '&' becomes AND -> punctuation to spaces -> collapse whitespace -> drop trailing legal-form words.
 */
public final class NameNormalizer {

    /** Configurable in later milestones; hard-coded default list for now. Only removed when TRAILING. */
    public static final Set<String> DEFAULT_LEGAL_SUFFIXES = Set.of(
            "LTD", "LIMITED", "LLC", "LLP", "INC", "INCORPORATED", "CORP", "CORPORATION", "PLC",
            "GMBH", "AG", "SA", "SAS", "SARL", "BV", "NV", "OY", "AB", "SRL", "SPA");

    private static final Pattern COMBINING_MARKS = Pattern.compile("\\p{M}+");
    private static final Pattern NON_ALNUM = Pattern.compile("[^\\p{L}\\p{N}]+");
    /** Dotted abbreviations of 2+ single letters: "S.A.", "J.R." -> "SA", "JR". "J. Smith" is untouched. */
    private static final Pattern DOTTED_ABBREVIATION = Pattern.compile("(?<![\\p{L}\\p{N}])(?:\\p{L}\\.){2,}");

    private final Set<String> legalSuffixes;

    public NameNormalizer() {
        this(DEFAULT_LEGAL_SUFFIXES);
    }

    public NameNormalizer(Set<String> legalSuffixes) {
        this.legalSuffixes = Set.copyOf(legalSuffixes);
    }

    /** Full comparison key, e.g. "Acme Ltd." -> "ACME", "Müller & Söhne GmbH" -> "MULLER AND SOHNE". */
    public String normalize(String name) {
        return String.join(" ", tokens(name));
    }

    public List<String> tokens(String name) {
        if (name == null || name.isBlank()) {
            return List.of();
        }
        String s = Normalizer.normalize(name, Normalizer.Form.NFKD);
        s = COMBINING_MARKS.matcher(s).replaceAll("");
        s = s.toUpperCase(Locale.ROOT).replace("&", " AND ");
        s = DOTTED_ABBREVIATION.matcher(s).replaceAll(m -> m.group().replace(".", ""));
        s = NON_ALNUM.matcher(s).replaceAll(" ").trim();
        if (s.isEmpty()) {
            return List.of();
        }
        List<String> tokens = new ArrayList<>(Arrays.asList(s.split("\\s+")));
        // Strip trailing legal-form words, but never reduce the name to nothing ("AG" alone stays "AG").
        while (tokens.size() > 1 && legalSuffixes.contains(tokens.get(tokens.size() - 1))) {
            tokens.remove(tokens.size() - 1);
        }
        return List.copyOf(tokens);
    }
}
