package com.example.reconciler.engine.model;

import java.util.List;

/** The batch item: one client, its open invoices and its payments awaiting reconciliation. Payments only compete for this client's invoices. */
public record WorkUnit(ClientView client, List<InvoiceView> invoices, List<PaymentView> payments) {}
