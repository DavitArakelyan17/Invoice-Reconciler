package com.example.reconciler.bench;

import com.example.reconciler.engine.model.ClientView;
import com.example.reconciler.engine.model.InvoiceView;
import com.example.reconciler.engine.model.PaymentView;
import java.util.List;
import java.util.Map;

/** A complete labelled workload. Payments have clientId == null: resolving the client is part of what is evaluated. */
public record Dataset(long seed, List<ClientView> clients, List<InvoiceView> invoices, List<PaymentView> payments,
                      Map<Long, Label> labels) {}
