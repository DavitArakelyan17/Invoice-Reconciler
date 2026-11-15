package com.example.reconciler.engine.model;

/** Final classification of one bank payment. */
public enum Outcome {
    /** Payment fully settles exactly the allocated invoice(s). Posted automatically. */
    AUTO_MATCH,
    /** Payment is smaller than the invoice outstanding; applied, invoice stays partially paid. Posted automatically. */
    PARTIAL_MATCH,
    /** Payment exceeds the invoice outstanding; invoice settled, the excess stays as client credit. Posted automatically. */
    OVERPAYMENT,
    /** Evidence is ambiguous, weak or conflicting: a human must decide. Nothing is posted. */
    REVIEW_REQUIRED,
    /** No plausible invoice found. Nothing is posted. */
    UNMATCHED;

    /** True when the engine's decision changes financial state (allocation + ledger). */
    public boolean posts() {
        return this == AUTO_MATCH || this == PARTIAL_MATCH || this == OVERPAYMENT;
    }
}
