# Matching algorithm

## Pipeline per payment (inside one client's work unit)
1. **Client resolution** (`ClientResolver`): payer account → client; else invoice reference found in the text; else exact normalised name; else fuzzy name via an inverted token index. If two clients tie, nothing is guessed: the payment goes to review (`AMBIGUOUS_CLIENT`).
2. **Candidates**: that client's open invoices in the payment currency (plus FX candidates if enabled), capped at K = 20 by a cheap pre-score.
3. **Rules** (each yields points and a stored evidence row):

| signal group | rule | points |
|---|---|---|
| reference | invoice no. exact / numeric core / near (typo) | 45 / 35 / 18 |
| account | payer account registered for client | 15 |
| amount | exact outstanding / partial / FX-converted | 35 / 12 / 25 |
| name | exact normalised / fuzzy (Jaro-Winkler ≥ 0.92) | 15 / ≤10 |
| date | in window / before issue / late | +10 / −15 / −5 |

4. **Decision**. A payment is auto-posted only if **all** hold: score ≥ 75; ≥ 2 independent signal groups; ≥ 1 strong signal (exact reference or exact amount); lead over the runner-up ≥ 15; no `CONFLICTING_EVIDENCE`. Otherwise `REVIEW_REQUIRED` (score ≥ 50) or `UNMATCHED`.
5. **Allocation shapes**: single invoice (full → `AUTO_MATCH`, less → `PARTIAL_MATCH`, more → `OVERPAYMENT` with remaining credit), or **multi-invoice** by bounded subset-sum (pool 25, size ≤ 6) when no single invoice fits.
6. Payments are processed strongest-first so a clear match cannot be starved by a weaker one; invoices consumed earlier in the unit are removed from later candidates.

## Why these safety conditions
Scores alone can be high for the wrong invoice (twin invoices with equal amounts, a typo that lands on another real number). Requiring independent signals, a margin and no contradiction makes a wrong *automatic* posting require several independent coincidences. The cost is recall: ambiguous cases go to humans on purpose.

## Complexity
- Resolution: token-index lookup, ≈ O(payment tokens × postings) instead of O(P × C).
- Decision per payment: O(K·R) with K ≤ 20 candidates and R = 13 rules; multi-invoice O(2^m), m ≤ 25 pool but pruned and size ≤ 6.
- Whole run: O(Σ over clients (p_c · K)) — **linear** in payments when invoices per client are bounded; a naive all-pairs matcher is O(P × I). The benchmark shows the gap (docs/benchmark-results/engine-benchmark.md).
- Memory: one page (200 clients) at a time.

## Money rules
`Money(BigDecimal, Currency)`; scale = the currency's minor units; HALF_EVEN only where explicitly rounding (FX); input with excess precision is *rejected*; adding different currencies throws. FX only from a stored dated rate (≤ 7 days old), cross-currency auto-match only if the converted amount settles the invoice within tolerance (1%), and the rate id is stored on the allocation.
