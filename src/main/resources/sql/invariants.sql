-- Financial invariants. Every row returned = one violated invariant; a healthy database returns ZERO rows.
-- Used by InvariantChecker (end of every run, in tests, and after benchmarks) and runnable by hand with psql.

-- I1/I6: invoice.outstanding = original - sum(allocations to it)
SELECT 'INVOICE_OUTSTANDING_MISMATCH' AS invariant, i.id AS entity_id
FROM invoice i
LEFT JOIN (SELECT invoice_id, SUM(invoice_amount_minor) AS allocated FROM allocation GROUP BY invoice_id) a ON a.invoice_id = i.id
WHERE i.status <> 'CANCELLED' AND i.outstanding_minor <> i.original_minor - COALESCE(a.allocated, 0)
UNION ALL
-- I2: payment.unallocated = amount - sum(allocations from it)   (payments in REVIEW/UNMATCHED/UNRECONCILED still hold their full amount)
SELECT 'PAYMENT_UNALLOCATED_MISMATCH', p.id
FROM bank_transaction p
LEFT JOIN (SELECT payment_id, SUM(payment_amount_minor) AS allocated FROM allocation GROUP BY payment_id) a ON a.payment_id = p.id
WHERE p.unallocated_minor <> GREATEST(p.amount_minor, 0) - COALESCE(a.allocated, 0)
UNION ALL
-- I4: every allocation has exactly one ledger entry with the same amount
SELECT 'ALLOCATION_WITHOUT_LEDGER', a.id
FROM allocation a LEFT JOIN ledger_entry l ON l.allocation_id = a.id
WHERE l.id IS NULL OR l.amount_minor <> a.invoice_amount_minor OR l.invoice_id <> a.invoice_id
UNION ALL
-- ledger consistency: the last ledger entry of an invoice records its current outstanding amount
SELECT 'LEDGER_BALANCE_MISMATCH', i.id
FROM invoice i
JOIN LATERAL (SELECT outstanding_after_minor FROM ledger_entry WHERE invoice_id = i.id ORDER BY id DESC LIMIT 1) l ON TRUE
WHERE i.outstanding_minor <> l.outstanding_after_minor
UNION ALL
-- a posted decision must have allocations, a non-posting decision must have none
SELECT 'DECISION_ALLOCATION_MISMATCH', d.id
FROM match_decision d
LEFT JOIN (SELECT decision_id, COUNT(*) AS n FROM allocation GROUP BY decision_id) a ON a.decision_id = d.id
WHERE (d.outcome IN ('AUTO_MATCH', 'PARTIAL_MATCH', 'OVERPAYMENT') AND COALESCE(a.n, 0) = 0)
   OR (d.outcome IN ('REVIEW_REQUIRED', 'UNMATCHED') AND COALESCE(a.n, 0) > 0);
