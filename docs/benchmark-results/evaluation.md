# Evaluation report (generated)

Dataset: seed=42, clients=3089, invoices=9427, payments=6000. Config: autoThreshold=75, reviewThreshold=50, margin=15, cap=20.

## 1. Overall (default configuration)

| metric | value |
|---|---|
| payments | 6000 (labelled matches 5531, must-not-post 469) |
| automatically posted | 4750 (auto rate 79.17%) |
| correct postings | 4750 |
| wrong postings | 0 (on must-not-post payments: 0) |
| **precision** | 100.00% |
| **recall** (correct auto / labelled matches) | 85.88% |
| false-discovery rate | 0.00% |
| **false-positive rate** (posted on must-not-post / must-not-post) | 0.00% |
| review rate | 15.03% |
| unmatched rate | 5.80% |
| safe routing (correct or reviewed / labelled matches) | 99.29% |

## 2. Per category

| category | n | auto-correct | auto-WRONG | review | unmatched |
|---|---|---|---|---|---|
| EXACT_REF | 1700 | 1700 | 0 | 0 | 0 |
| NAME_VARIANT | 667 | 667 | 0 | 0 | 0 |
| REF_FORMAT | 575 | 575 | 0 | 0 | 0 |
| REF_TYPO | 277 | 12 | 0 | 243 | 22 |
| NO_REF_EXACT_AMOUNT | 514 | 418 | 0 | 96 | 0 |
| PARTIAL | 560 | 560 | 0 | 0 | 0 |
| OVERPAY | 185 | 149 | 0 | 36 | 0 |
| MULTI_INVOICE | 204 | 204 | 0 | 0 | 0 |
| AMBIGUOUS_TWIN | 215 | 0 | 0 | 215 | 0 |
| SIMILAR_CLIENT | 169 | 0 | 0 | 152 | 17 |
| THIRD_PARTY | 173 | 173 | 0 | 0 | 0 |
| LATE_PAYMENT | 292 | 292 | 0 | 0 | 0 |
| WRONG_CURRENCY | 101 | 0 | 0 | 91 | 10 |
| NO_MATCH | 299 | 0 | 0 | 0 | 299 |
| NEGATIVE | 69 | 0 | 0 | 69 | 0 |

## 3. Threshold sweep (autoThreshold)

| T_auto | posted | correct | wrong | precision | recall | auto rate | review rate | safe routing |
|---|---|---|---|---|---|---|---|---|
| 50 | 5032 | 5023 | 9 | 99.82% | 90.82% | 83.87% | 10.30% | 99.11% |
| 55 | 4957 | 4952 | 5 | 99.90% | 89.53% | 82.62% | 11.57% | 99.20% |
| 60 | 4911 | 4906 | 5 | 99.90% | 88.70% | 81.85% | 12.33% | 99.20% |
| 65 | 4791 | 4786 | 5 | 99.90% | 86.53% | 79.85% | 14.33% | 99.20% |
| 70 | 4786 | 4786 | 0 | 100.00% | 86.53% | 79.77% | 14.42% | 99.29% |
| 75 | 4750 | 4750 | 0 | 100.00% | 85.88% | 79.17% | 15.03% | 99.29% |
| 80 | 4326 | 4326 | 0 | 100.00% | 78.21% | 72.10% | 22.10% | 99.29% |
| 85 | 3995 | 3995 | 0 | 100.00% | 72.23% | 66.58% | 27.63% | 99.31% |
| 90 | 3832 | 3832 | 0 | 100.00% | 69.28% | 63.87% | 30.38% | 99.31% |
| 95 | 3545 | 3545 | 0 | 100.00% | 64.09% | 59.08% | 35.18% | 99.31% |
| 100 | 2914 | 2914 | 0 | 100.00% | 52.68% | 48.57% | 45.75% | 99.33% |

## 4. Rule ablation (one rule disabled at a time)

| disabled rule | posted | wrong | precision | recall | review rate |
|---|---|---|---|---|---|
| (none, baseline) | 4750 | 0 | 100.00% | 85.88% | 15.03% |
| REF_INVOICE_NO_EXACT | 2609 | 0 | 100.00% | 47.17% | 41.90% |
| REF_INVOICE_NUMERIC_CORE | 4482 | 0 | 100.00% | 81.03% | 19.48% |
| REF_INVOICE_NO_NEAR | 4749 | 0 | 100.00% | 85.86% | 15.05% |
| CLIENT_ACCOUNT_KNOWN | 4178 | 0 | 100.00% | 75.54% | 24.60% |
| AMOUNT_EXACT | 2661 | 6 | 99.77% | 48.00% | 37.73% |
| AMOUNT_PARTIAL | 4626 | 0 | 100.00% | 83.64% | 17.03% |
| NAME_EXACT_NORM | 4326 | 0 | 100.00% | 78.21% | 22.10% |
| NAME_FUZZY | 4750 | 0 | 100.00% | 85.88% | 13.07% |
| DATE_IN_WINDOW | 4199 | 0 | 100.00% | 75.92% | 22.25% |
| DATE_BEFORE_ISSUE | 4747 | 0 | 100.00% | 85.83% | 15.13% |
| DATE_LATE | 4750 | 0 | 100.00% | 85.88% | 15.03% |
| MULTI_INVOICE (feature off) | 4655 | 109 | 97.66% | 82.19% | 16.62% |

## 5. Candidate cap sensitivity

| cap K | precision | recall |
|---|---|---|
| 1 | 99.92% | 88.88% |
| 2 | 100.00% | 85.88% |
| 3 | 100.00% | 85.88% |
| 5 | 100.00% | 85.88% |
| 20 | 100.00% | 85.88% |

## 6. FX scenario (dataset with cross-currency settlements, rate source = fixed demo table)

| mode | posted | wrong | precision | recall | FX_SETTLEMENT correct / total |
|---|---|---|---|---|---|
| FX disabled (never converts) | 4645 | 0 | 100.00% | 82.52% | 0 / 173 |
| FX enabled (stored rate, 1% tolerance) | 4768 | 0 | 100.00% | 84.70% | 123 / 173 |

## 7. Stability across seeds (3000 clients each, default config)

| seed | precision | recall | wrong | review rate | unmatched rate |
|---|---|---|---|---|---|
| 1 | 100.00% | 85.35% | 0 | 15.36% | 6.40% |
| 2 | 100.00% | 85.94% | 0 | 15.05% | 6.08% |
| 3 | 100.00% | 86.20% | 0 | 15.23% | 5.47% |
| 4 | 100.00% | 86.45% | 0 | 14.38% | 5.98% |
| 5 | 100.00% | 85.47% | 0 | 15.68% | 5.57% |
| mean | 100.00% | 85.88% | | | |
