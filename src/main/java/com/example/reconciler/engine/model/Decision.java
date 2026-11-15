package com.example.reconciler.engine.model;

import com.example.reconciler.common.Money;
import java.util.List;

/**
 * Complete, self-explaining result for one payment. Persisted as-is: nothing is recomputed later.
 * creditRemaining is the part of the payment left unallocated after this decision.
 */
public record Decision(long paymentId, Outcome outcome, int score, Band band, Long primaryInvoiceId,
                       List<String> reasonCodes, List<EvidenceItem> evidence, List<Allocation> allocations,
                       Money creditRemaining, int runnerUpScore) {

    /** Same evidence, different outcome (e.g. a posting decision downgraded to review after an allocation conflict). Downgraded decisions carry no allocations. */
    public Decision downgradedToReview(List<String> reasons, Money fullAmount) {
        return new Decision(paymentId, Outcome.REVIEW_REQUIRED, score, band, primaryInvoiceId, reasons, evidence,
                List.of(), fullAmount, runnerUpScore);
    }
}
