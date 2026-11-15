package com.example.reconciler.engine.model;

import com.example.reconciler.common.Money;
import java.time.LocalDate;

/** Read-only snapshot of an open invoice as seen by the engine. */
public record InvoiceView(long id, long clientId, String invoiceNo, LocalDate issueDate, LocalDate dueDate,
                          Money original, Money outstanding) {}
