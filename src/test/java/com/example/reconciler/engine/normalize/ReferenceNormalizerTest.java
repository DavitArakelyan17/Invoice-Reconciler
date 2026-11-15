package com.example.reconciler.engine.normalize;

import static com.example.reconciler.engine.normalize.ReferenceNormalizer.Mention.EXACT;
import static com.example.reconciler.engine.normalize.ReferenceNormalizer.Mention.NONE;
import static com.example.reconciler.engine.normalize.ReferenceNormalizer.Mention.NUMERIC_CORE;
import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class ReferenceNormalizerTest {

    private final ReferenceNormalizer r = new ReferenceNormalizer();

    @Test
    void canonicalKey() {
        assertThat(r.canonicalKey("INV-2026-0042")).isEqualTo("INV20260042");
        assertThat(r.canonicalKey("inv 2026/0042")).isEqualTo("INV20260042");
    }

    @Test
    void exactMentionWithNoise() {
        assertThat(r.mentions("Payment for inv-2026-0042 thanks", "INV-2026-0042")).isEqualTo(EXACT);
        assertThat(r.mentions("INV 2026 0042", "INV-2026-0042")).isEqualTo(EXACT);
    }

    @Test
    void numericCoreMentionIsWeaker() {
        assertThat(r.mentions("invoice 2026 0042", "INV-2026-0042")).isEqualTo(NUMERIC_CORE);
        assertThat(r.mentions("Rechnung 20260042", "INV-2026-0042")).isEqualTo(NUMERIC_CORE);
    }

    @Test
    void notFooledByLongerNumbers() {
        assertThat(r.mentions("INV-2026-00421", "INV-2026-0042")).isEqualTo(NONE);
        assertThat(r.mentions("ref 120260042", "INV-2026-0042")).isEqualTo(NONE);
    }

    @Test
    void shortNumbersAreNotEvidence() {
        // the full key INV42 is absent from "invoice 42" (-> INVOICE42) and core "42" is below the minimum length
        assertThat(r.mentions("invoice 42", "INV-42")).isEqualTo(NONE);
        assertThat(r.mentions("paid 42 euros", "42")).isEqualTo(NONE);
    }

    @Test
    void emptyInputs() {
        assertThat(r.mentions(null, "INV-1")).isEqualTo(NONE);
        assertThat(r.mentions("INV-1", "")).isEqualTo(NONE);
    }
}
