package com.example.reconciler.engine.candidate;

import com.example.reconciler.common.Money;
import com.example.reconciler.engine.FxRateProvider;
import com.example.reconciler.engine.model.InvoiceView;

/**
 * A (payment, invoice) pair that survived blocking. 'remaining' is what the invoice still owes (live engine state),
 * 'comparable' is the payment's unallocated amount expressed in the invoice currency (converted when fx != null).
 */
public record Candidate(InvoiceView invoice, Money remaining, Money comparable, FxRateProvider.Quote fx) {
    public boolean crossCurrency() {
        return fx != null;
    }
}
