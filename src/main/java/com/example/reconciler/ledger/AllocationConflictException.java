package com.example.reconciler.ledger;

/** A conditional update found the invoice or payment changed underneath us (someone else allocated first). */
public class AllocationConflictException extends RuntimeException {
    public AllocationConflictException(String message) {
        super(message);
    }
}
