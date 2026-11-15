package com.example.reconciler.ledger;

/** The payment is no longer in a state this decision may act on (already reconciled by someone else): skip, do not post. */
public class PaymentStateException extends RuntimeException {
    public PaymentStateException(String message) {
        super(message);
    }
}
