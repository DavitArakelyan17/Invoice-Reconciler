package com.example.reconciler.engine.model;

import com.example.reconciler.common.Money;
import java.time.LocalDate;

/** Read-only snapshot of a bank payment. clientId is null until the client has been resolved. */
public record PaymentView(long id, Long clientId, String bankAccount, String payerName, String reference,
                          LocalDate valueDate, Money amount, Money unallocated) {

    public PaymentView withClient(Long newClientId) {
        return new PaymentView(id, newClientId, bankAccount, payerName, reference, valueDate, amount, unallocated);
    }
}
