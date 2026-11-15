package com.example.reconciler.bench;

import java.util.Set;

/** Ground truth for one payment. expectedInvoices is empty when the payment must NOT be posted to any invoice. */
public record Label(Category category, Set<Long> expectedInvoices) {
    public boolean isMatch() {
        return !expectedInvoices.isEmpty();
    }
}
