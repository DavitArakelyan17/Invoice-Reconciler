package com.example.reconciler.engine.similarity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.util.List;
import org.junit.jupiter.api.Test;

class SimilarityTest {

    @Test
    void levenshteinKnownValues() {
        assertThat(Levenshtein.distance("KITTEN", "SITTING")).isEqualTo(3);
        assertThat(Levenshtein.distance("", "ABC")).isEqualTo(3);
        assertThat(Levenshtein.distance("ABC", "ABC")).isZero();
        assertThat(Levenshtein.distance("20260042", "20260043")).isEqualTo(1);
    }

    @Test
    void levenshteinSymmetricAndBounded() {
        assertThat(Levenshtein.distance("FLAW", "LAWN")).isEqualTo(Levenshtein.distance("LAWN", "FLAW"));
        assertThat(Levenshtein.similarity("ABC", "XYZ")).isBetween(0.0, 1.0);
        assertThat(Levenshtein.similarity("", "")).isEqualTo(1.0);
    }

    @Test
    void jaroWinklerReferenceValues() { // standard published reference pairs
        assertThat(JaroWinkler.similarity("MARTHA", "MARHTA")).isCloseTo(0.9611, within(0.0005));
        assertThat(JaroWinkler.similarity("DIXON", "DICKSONX")).isCloseTo(0.8133, within(0.0005));
        assertThat(JaroWinkler.similarity("DWAYNE", "DUANE")).isCloseTo(0.84, within(0.0005));
    }

    @Test
    void jaroWinklerProperties() {
        assertThat(JaroWinkler.similarity("ACME", "ACME")).isEqualTo(1.0);
        assertThat(JaroWinkler.similarity("ABC", "XYZ")).isZero();
        assertThat(JaroWinkler.similarity("", "")).isEqualTo(1.0);
        assertThat(JaroWinkler.similarity("", "A")).isZero();
        assertThat(JaroWinkler.similarity("JONES", "JOHNSON"))
                .isEqualTo(JaroWinkler.similarity("JOHNSON", "JONES"));
    }

    @Test
    void tokenSetIgnoresWordOrder() {
        assertThat(TokenSetSimilarity.similarity(List.of("SMITH", "JOHN", "CONSULTING"),
                List.of("JOHN", "SMITH", "CONSULTING"))).isEqualTo(1.0);
        assertThat(TokenSetSimilarity.similarity(List.of(), List.of("A"))).isZero();
    }

    @Test
    void differentCompaniesScoreLow() {
        assertThat(TokenSetSimilarity.similarity(List.of("ACME"), List.of("GLOBEX"))).isLessThan(0.7);
    }
}
