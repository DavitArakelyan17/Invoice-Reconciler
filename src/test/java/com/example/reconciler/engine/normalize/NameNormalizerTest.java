package com.example.reconciler.engine.normalize;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class NameNormalizerTest {

    private final NameNormalizer n = new NameNormalizer();

    @Test
    void caseAndPunctuationAndSuffix() {
        assertThat(n.normalize("Acme Ltd.")).isEqualTo("ACME");
        assertThat(n.normalize("ACME LIMITED")).isEqualTo("ACME");
        assertThat(n.normalize("  acme,   ltd  ")).isEqualTo("ACME");
    }

    @Test
    void diacriticsAndAmpersand() {
        assertThat(n.normalize("Müller & Söhne GmbH")).isEqualTo("MULLER AND SOHNE");
        assertThat(n.normalize("Café Zoë S.A.")).isEqualTo("CAFE ZOE");
    }

    @Test
    void suffixOnlyRemovedWhenTrailingAndNeverEmptiesName() {
        assertThat(n.normalize("Inc Holdings")).isEqualTo("INC HOLDINGS");
        assertThat(n.normalize("AG")).isEqualTo("AG");
        assertThat(n.normalize("Foo Bar Co Ltd")).isEqualTo("FOO BAR CO");
    }

    @Test
    void dottedAbbreviationsAreGluedButInitialsStaySeparate() {
        assertThat(n.normalize("Café Zoë S.A.")).isEqualTo("CAFE ZOE");   // S.A. is a legal form, not two tokens
        assertThat(n.normalize("J. Smith Ltd")).isEqualTo("J SMITH");
        assertThat(n.normalize("J.R. Smith")).isEqualTo("JR SMITH");
    }

    @Test
    void nullAndBlank() {
        assertThat(n.normalize(null)).isEmpty();
        assertThat(n.normalize("   ")).isEmpty();
        assertThat(n.tokens("...")).isEmpty();
    }
}
