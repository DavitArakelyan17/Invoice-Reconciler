package com.example.reconciler.engine.model;

import com.example.reconciler.common.Money;

/**
 * Part of a payment applied to an invoice. invoiceAmount is in the invoice currency, paymentAmount in the payment currency
 * (identical when currencies match). fxRateId is set only for cross-currency allocations.
 */
public record Allocation(long paymentId, long invoiceId, Money invoiceAmount, Money paymentAmount, Long fxRateId) {}
