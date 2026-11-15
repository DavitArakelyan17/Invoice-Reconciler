package com.example.reconciler.bench;

/** Controlled match types of the synthetic dataset; every payment carries one as ground truth. */
public enum Category {
    EXACT_REF, NAME_VARIANT, REF_FORMAT, REF_TYPO, NO_REF_EXACT_AMOUNT, PARTIAL, OVERPAY, MULTI_INVOICE,
    AMBIGUOUS_TWIN, SIMILAR_CLIENT, THIRD_PARTY, LATE_PAYMENT, WRONG_CURRENCY, NO_MATCH, NEGATIVE, FX_SETTLEMENT
}
