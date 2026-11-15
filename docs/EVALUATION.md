# Evaluation

All numbers are produced by `scripts/run-engine-evaluation.sh` (reports in docs/benchmark-results/). Nothing is edited by hand.

## Method
- **Data**: synthetic, seeded generator with ground-truth labels. 15 scenario categories: exact reference, reference format variants, reference typos, name variants, no-reference-exact-amount, partial payments, overpayments, multi-invoice payments, twin (ambiguous) invoices, similar client names, third-party payers, late payments, wrong currency, no match, refunds; optionally cross-currency settlements.
- **Ground truth per payment**: the correct invoice set, or "must not post".
- **Metrics**: precision (correct postings / postings), recall (correct postings / labelled matches), false-positive rate (postings on must-not-post payments / must-not-post), auto rate, review rate, "safe routing" (correct or sent to a human).
- **Business reading**: a wrong automatic posting costs far more than a review, so the configuration is chosen for precision first.

## Results (seed 42, 3,000 clients, 6,000 payments, default config: threshold 75)
| metric | value |
|---|---|
| precision | 100.00 % (0 wrong of 4,750 postings) |
| recall | 85.88 % |
| false-positive rate | 0.00 % |
| auto / review / unmatched | 79.2 % / 15.0 % / 5.8 % |
| safe routing | 99.29 % |

Across 5 other seeds: precision 100 % every time, recall 85.4–86.5 %.

**Threshold sweep** (report §3): lowering the threshold to 50 buys recall 90.8 % at the price of 9 wrong postings (99.82 % precision). From 70 upward there are 0 wrong postings; 75 is the knee: above it recall drops quickly (80 → 78.2 %, 90 → 69.3 %) with no precision gain. This is the justification for the default.

**Ablation** (report §4) shows which rules carry the system: removing the exact-reference rule drops recall from 85.9 % to 47.2 %; removing the exact-amount rule causes the only precision loss (6 wrong); disabling multi-invoice allocation creates 109 wrong postings, because a multi-invoice payment then partially pays one invoice. Disabling the fuzzy-name rule changes no posting; it only moves about 2 points of payments (15.0 % → 13.1 %) from review to unmatched, so on this data its value is to surface review candidates, not to post.

**Candidate cap** (§5): K = 1 already loses precision (99.92 %); K ≥ 2 is stable. We use 20 for headroom.

**FX** (§6): with a stored rate and 1 % tolerance, 123 of 173 cross-currency settlements post correctly, with 0 wrong; the remaining 50 fall outside the tolerance (fees/rounding) and go to review.

## Honest limits (say these before the committee does)
1. **Synthetic data.** The generator encodes my assumptions about how payments look. 100 % precision on synthetic data is *not* a claim about real bank data.
2. **Tuned on the same generator.** Several fixes (multi-invoice mis-post, sibling-number typo confusion) were found by this evaluation and fixed in the engine. Seeds 1–5 were not used for tuning, which is why they are reported, but they come from the same generator.
3. **Category mix is mine.** Recall depends directly on how many hard categories (typos, twins) the generator creates.
4. **No comparison to a real baseline** other than a naive all-pairs matcher used for the performance comparison.
What would make it stronger: anonymised real statements from one company, with a human-labelled sample of 200–500 payments.

## Performance — what is and is not measured
- `engine-benchmark.md`: in-memory **engine only** (resolution + decisions, no DB, no Spring). Blocked vs naive all-pairs matcher; serial vs parallel.
- `db-benchmark.md`: end-to-end Spring Batch + PostgreSQL. **Generated only when you run `scripts/run-db-benchmark.sh`**. The brief's target "10,000 accounts in 10 s" is judged **only from that file**, on the machine that produced it. Until then the project makes no claim about it.
