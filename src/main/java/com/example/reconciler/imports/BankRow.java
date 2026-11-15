package com.example.reconciler.imports;

import com.example.reconciler.common.Money;
import java.time.LocalDate;

/** A validated bank statement line, ready to become a bank_transaction. */
public record BankRow(int lineNo, String statementAccount, String bankTxnId, LocalDate bookingDate, LocalDate valueDate,
                      Money amount, String payerAccount, String payerName, String reference, String contentHash) {}
