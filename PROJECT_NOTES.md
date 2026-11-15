# PROJECT_NOTES.md — Automated B2B Invoice Reconciler

Status: **Implementation complete (M0–M13 written); engine/SQL verified, Spring layers awaiting the owner's first `mvn verify`.** See docs/TESTING_AND_VERIFICATION.md.

## Milestone status

| Phase | Status |
|---|---|
| 1 Analysis & requirements | Done — Q1–Q8 resolved by architect (delegated by owner), see docs/PHASE2_DESIGN.md §0 |
| 2 Architecture & design | Approved by owner |
| 3 Implementation plan | Approved by owner |
| 4 Incremental build | M0–M1 owner-verified. M2–M12 written: engine, SQL, import, posting, Batch job, review, API, integration tests, DB benchmark runner. Engine + SQL + CSV parser verified in sandbox; Spring/JDBC/Batch code reviewed by a second reviewer but not compiled |
| 5 Verification & hardening | Engine evaluation + engine benchmark done (docs/benchmark-results). Owner must run `mvn verify` and `scripts/run-db-benchmark.sh` |
| 6 Documentation & defence | Done: README, ARCHITECTURE, ALGORITHM, EVALUATION, api, TESTING_AND_VERIFICATION, DEFENCE_QA, REPORT_OUTLINE |

## Decision log

| # | Decision | Alternatives | Reason | Consequence | State |
|---|---|---|---|---|---|
| D1 | Modular monolith (Spring Boot + Spring Batch) | Microservices | Solo student; one DB transaction boundary protects ledger integrity | Simpler deployment/testing | Proposed |
| D2 | PostgreSQL | MySQL, H2 | Strong constraints, partial unique indexes, `SKIP LOCKED`, Testcontainers support | Needs Docker for tests | Proposed (Q4) |
| D3 | "Ontology" = formal vocabulary + rule/relationship model in DB/YAML | RDF/OWL/Jena | No reasoning need that justifies the stack | Less buzzword, more defensible | Proposed |
| D4 | MVP is single-currency per match (no FX conversion) | Full FX | FX adds a rate model, rounding policy, realised gain/loss | FX is a separately approved advanced feature | Proposed (Q3) |
| D5 | Java 25 LTS, Spring Boot 4.0.x, Spring Batch 6.0.x, Flyway, Maven | Java 21 / Boot 3.5 | Current stable generation; verify exact patches at scaffold | Fallback Java 21 | Proposed |
| D6 | Money as BIGINT minor units + CHAR(3) currency; BigDecimal in Java | NUMERIC | Exact integer SQL conditional updates, simple CHECKs | Convert at boundary | Proposed |
| D7 | Per-client work unit as batch item; pure engine library | Per-payment items | Removes O(P×I), consistent in-memory allocation, safe partitioning | Unresolved-client payments handled in Step 1 | Proposed |
| D8 | Conditional-UPDATE optimistic allocation + payment claim + unique keys | Pessimistic locks | Simpler, idempotent, restart-safe | Conflicts downgrade to review | Proposed |
| D10 | Use `spring-boot-starter-batch-jdbc`, not `spring-boot-starter-batch` | plain starter | In Boot 4 the plain starter keeps batch metadata in memory, which breaks restartability (NFR-04) | Source: Boot 4.0 migration guide | Verified from docs |
| D11 | Default autoThreshold = 75 | 50..100 | Threshold sweep: 0 wrong postings from 70 up; recall falls fast above 75 | docs/EVALUATION.md | Evidence-based |
| D12 | JPA and springdoc dropped; plain JDBC + hand-written API docs | JPA, springdoc | Bulk/conditional SQL is central; avoids Jackson 2/3 and library-version risk | Plan M2/M12 amended | Decided |
| D13 | M11 delivered as parallel decision computation, not Batch partitioning | Partitioned step | Decisions are pure/CPU-bound; DB posting serial per page; partitioning listed as future work | Honest deviation from Phase 3 | Decided |
| D14 | API-key filter with OPERATOR/REVIEWER/AUDITOR roles | Spring Security/OIDC | Proportionate; shows segregation of duties | Listed as limitation | Decided |
| D15 | FX: stored dated rate ≤7 days, 1% tolerance, rate id on allocation; cross-currency auto only if it settles | Live rates | Reproducibility and auditability | 123/173 FX settlements post, 0 wrong | Decided |
| D16 | Restart = same runId; JobRepository last execution + JobOperator.restart | new run | Same Batch job instance; idempotent writes | RestartAfterFaultIT | Decided |
| D9 | FX = Milestone 10, multi-invoice = Milestone 9, partitioning = M11 | In MVP | Protect core correctness | Documented as advanced | Proposed |

## TODO
- [x] Q1–Q8 resolved (owner delegated)
- [x] Owner approved Phase 2
- [x] Owner approved Phase 3 plan
- [x] M0/M1 verified by owner
- [ ] Owner runs `docker compose up -d --wait && mvn verify` on the full project and reports any errors
- [ ] Owner runs `scripts/run-db-benchmark.sh 10000` and commits docs/benchmark-results/db-benchmark.md
- [ ] Review Phase 1 with supervisor

---

# PHASE 1 — ANALYSIS AND REQUIREMENTS

## 1. Problem in plain language

A B2B company issues invoices to many clients. Clients pay by bank transfer, and the bank statement shows only: an amount, a date, a payer name, and a free-text reference. Accounts-receivable staff must work out *which invoice(s) each transfer pays*, then reduce what the client owes. Today this is manual and error-prone because:

- payer names differ from client names ("ACME Ltd" vs "Acme Limited" vs "ACME LTD.");
- references are typed by humans ("INV-2024-0042" vs "inv 2024 42" vs "invoice 42");
- payments arrive early, late, or in several pieces (partial payment), or pay several invoices at once;
- the same bank file may be imported twice;
- bank fees can make the received amount slightly lower than the invoice.

**The system's job:** ingest payments and open invoices → normalise → generate plausible candidate pairs → score them with explicit rules → auto-resolve only *safe* matches → route ambiguous ones to a human → post ledger entries exactly once → keep a full audit trail that explains every decision.

**Real-world workflow**
1. Import bank statement file (staging) → validate → reject/flag bad rows, detect duplicates.
2. Invoices already exist (imported/created via API).
3. Start a reconciliation run.
4. Engine produces a decision per payment: `AUTO_MATCH`, `REVIEW_REQUIRED`, `UNMATCHED` (+ `PARTIAL_MATCH`, `OVERPAYMENT` by sub-outcome).
5. Auto-matches post allocations + ledger entries + audit events.
6. Accountant works the review queue; each resolution posts like an auto-match, but with a human approver.
7. Balances and history are queryable.

**Hidden complexity (why this is not CRUD)**
- Safety asymmetry: a false positive (wrongly closing an invoice) is much worse than sending a case to review. Thresholds must reflect that.
- Double allocation: two payments competing for one invoice, or one payment matched by two concurrent runs.
- Idempotency across imports, runs, retries and restarts.
- Money: minor units differ per currency (JPY 0, EUR 2, KWD 3); rounding must be explicit.
- Conflicts: one payment with two equally good invoices → must not pick arbitrarily.
- Explainability: each decision must be reconstructable later from stored evidence, not recomputed.
- Performance claim (10,000 / 10 s) must be defined before it can be tested.

## 2. Requirements

### 2.1 Functional (priority: M = MVP, A = advanced)

| ID | Requirement | Pri |
|---|---|---|
| FR-01 | Import clients and open invoices (CSV and REST) with validation | M |
| FR-02 | Import bank transaction files (CSV) into a **staging** table; row-level validation; per-row rejection reasons | M |
| FR-03 | Detect duplicate bank transactions (same bank txn ID per account/source, and content hash fallback) | M |
| FR-04 | Normalise payer names, references, dates, amounts, currency codes | M |
| FR-05 | Candidate generation using indexed blocking keys (currency, client, amount, reference tokens, date window) with a per-payment candidate cap | M |
| FR-06 | Deterministic rules (exact invoice number in reference; exact client + amount + currency; date window) | M |
| FR-07 | Fuzzy rules (Jaro-Winkler / token-set name similarity; reference similarity) — only as supporting evidence, never as sole proof | M |
| FR-08 | Configurable weighted scoring, hard constraints, thresholds, confidence bands, conflict handling | M |
| FR-09 | Decision outcomes `AUTO_MATCH`, `REVIEW_REQUIRED`, `UNMATCHED`, `PARTIAL_MATCH`, `OVERPAYMENT` | M |
| FR-10 | Persist explanation per decision: entities, allocated amount, residual, rules fired, per-rule evidence, score, band, reason codes | M |
| FR-11 | Post allocations and **append-only ledger entries**; balances derived from / checked against ledger | M |
| FR-12 | Spring Batch reconciliation job: restartable, chunked, retry/skip, job parameters | M |
| FR-13 | Manual review queue: list cases, submit resolution (approve candidate / reject / allocate manually) | M |
| FR-14 | Audit events (immutable) for imports, decisions, postings, resolutions | M |
| FR-15 | REST API: import, run, status/summary, decisions, review, audit, balances | M |
| FR-16 | Partial payments (one invoice paid by several transfers) | M (recommended) |
| FR-17 | One payment covering several invoices (subset-sum style allocation) | A |
| FR-18 | FX conversion with auditable rate table | A |
| FR-19 | Reversals/refunds/chargebacks (negative payments) | A (MVP: detect and send to review) |
| FR-20 | Fee tolerance (e.g. bank fee shortfall ≤ configured amount) | A (config-gated) |
| FR-21 | Synthetic dataset generator with ground-truth labels | M |
| FR-22 | Evaluation harness (precision, recall, FPR, auto/review/unmatched rate) | M |
| FR-23 | Minimal dashboard | Optional |

### 2.2 Non-functional

| ID | Requirement |
|---|---|
| NFR-01 | Money only as `BigDecimal` / `NUMERIC`; currency as ISO 4217 code; minor units from `java.util.Currency`; explicit rounding mode (`HALF_EVEN` proposed, documented) |
| NFR-02 | Correctness invariants enforced in DB (CHECK, FK, UNIQUE) and not only in code |
| NFR-03 | Idempotency: re-running or re-importing never creates duplicate financial effect |
| NFR-04 | Restartability: a crashed job resumes without double posting |
| NFR-05 | Concurrency: two simultaneous runs cannot allocate the same payment/invoice amount twice |
| NFR-06 | Explainability: every decision reproducible from stored evidence |
| NFR-07 | Observability: structured logs with run ID, Micrometer metrics (decisions by outcome, run duration, throughput) |
| NFR-08 | Testability: unit, repository (Testcontainers), batch restart, concurrency, end-to-end |
| NFR-09 | Security basics: input validation, parameterised queries, role separation (viewer / reviewer / admin) if auth is in scope, no PII in logs |
| NFR-10 | Performance target per §7 below, measured, not assumed |
| NFR-11 | Maintainability: modular monolith, readable code, documented |

## 3. Stakeholders and use cases

**Actors:** AR accountant/clerk (reviews), finance manager (approves rules/thresholds, reads reports), system operator (runs imports/jobs), auditor (read-only audit), and the university supervisor/examiners (evaluation evidence).

| UC | Use case | Actor |
|---|---|---|
| UC-1 | Import clients/invoices | Operator |
| UC-2 | Import bank statement file | Operator |
| UC-3 | Start reconciliation run | Operator |
| UC-4 | Check run status & summary | Operator / Manager |
| UC-5 | Inspect a decision and its explanation | Accountant / Auditor |
| UC-6 | Work the review queue and resolve a case | Accountant |
| UC-7 | View account/invoice balance and ledger history | Accountant / Auditor |
| UC-8 | View audit trail | Auditor |
| UC-9 | Tune rule weights/thresholds (versioned) | Manager |
| UC-10 | Generate synthetic data and run benchmark/evaluation | Student (project-only) |

## 4. Domain glossary and proposed entities

**Glossary**
- *Client*: a customer organisation with known name, aliases, and optional bank identifiers.
- *Invoice (receivable)*: amount a client owes; has original and **outstanding** amount, currency, dates, status (`OPEN`, `PARTIALLY_PAID`, `PAID`, `CANCELLED`).
- *Bank transaction*: inbound credit seen on a statement; immutable once imported.
- *Staging row*: raw imported row before validation/promotion.
- *Candidate*: a (payment, invoice) pair that survived blocking.
- *Match decision*: engine outcome for a payment, with score, band and explanation.
- *Allocation*: a specific amount of a payment applied to a specific invoice.
- *Ledger entry*: append-only financial record (debit/credit) produced by an allocation; balance is the sum of entries.
- *Blocking key*: cheap indexed attribute used to restrict which pairs are compared.
- *Reason code*: stable machine-readable explanation token (e.g. `REF_EXACT_INVOICE_NO`, `NAME_FUZZY_HIGH`, `AMOUNT_EXACT`, `DATE_OUTSIDE_WINDOW`).
- *Ontology (here)*: controlled vocabulary of rule types, reason codes, alias relations (client ↔ alias ↔ legal suffix), and rule-to-weight maps. Implemented as relational tables + versioned config, not RDF/OWL.

**Proposed entities** (detailed schema in Phase 2)
`client`, `client_alias`, `invoice`, `bank_import_batch`, `bank_transaction_staging`, `bank_transaction`, `reconciliation_run`, `rule_config` (versioned), `match_candidate`, `match_decision`, `match_evidence`, `allocation`, `ledger_entry`, `review_case`, `review_resolution`, `audit_event`, `fx_rate` (advanced only).

## 5. Ambiguities, risks, assumptions

**Ambiguities in the original brief**
1. "10,000 multi-currency ledger accounts" — accounts, transactions, or invoices? Multi-currency implies FX *or* just per-currency matching.
2. "Within 10 seconds" — does it include file import, DB I/O, and the batch job's metadata overhead?
3. "Triggers account balance updates" — ledger posting vs. mutable balance column.
4. "Ontology" — formal semantic web or a rule vocabulary?
5. "Asynchronous" — async REST-triggered job, parallel steps, or both?

**Risks**
| Risk | Mitigation |
|---|---|
| Scope creep (FX, multi-invoice, reversals) | Separate approved advanced features |
| False positives from fuzzy name matching | Hard constraints (currency, amount tolerance) + require ≥2 independent signals for auto-match |
| 10 s target missed | Measure early on baseline; define target precisely; report honestly |
| Spring Batch metadata overhead on small jobs | Measure; discuss in report |
| Concurrency bugs | Row locks / optimistic version + unique constraints + dedicated tests |
| Over-reliance on generated code | Milestone-by-milestone review; you keep a personal contribution log |
| Synthetic data too easy → inflated metrics | Include adversarial cases (similar names, equal amounts, typos, near-duplicates) and report per-category results |

**Assumptions (proposed; pending confirmation)**
- A1: Only inbound credits are reconciled; negative amounts are flagged for review (reversals out of MVP).
- A2: Reconciliation is **per payment → invoice(s)** within a client, with client balance derived from ledger. Per-client-account totals are a reporting view.
- A3: MVP matches only same-currency payment/invoice pairs; cross-currency goes to `REVIEW_REQUIRED` with reason `CURRENCY_MISMATCH`.
- A4: Partial payments supported; overpayment leaves unapplied credit on the client (not auto-refunded).
- A5: Rounding: `HALF_EVEN` at the currency's minor unit; amounts compared in minor units (integers) internally.
- A6: Date window default: payment value date within [issue date, due date + N days]; N configurable.
- A7: Imports are CSV; REST used for invoices/clients and control operations.
- A8: PostgreSQL; Java current LTS + compatible stable Spring Boot/Batch (versions verified and justified in Phase 2).
- A9: Authentication is minimal (basic roles) unless the university requires more.

## 6. Scope

**MVP (must-have)**
Single-currency matching; CSV import with staging/validation/duplicate detection; normalisation; blocking + candidate cap; deterministic + fuzzy rules; weighted score with bands; outcomes AUTO/REVIEW/UNMATCHED; **partial payment** and overpayment (one payment → one invoice, possibly with residual); append-only ledger + audit; restartable Spring Batch job with idempotency; review queue API; synthetic generator + evaluation; benchmark; tests; REST docs (OpenAPI).

**Advanced (separately approved, in rank order)**
1. One payment → multiple invoices (bounded subset search, tested for no double allocation)
2. Fee tolerance
3. FX conversion with rate table and realised difference
4. Reversals/refunds
5. Partitioned parallel step; benchmark comparison vs. single-threaded
6. Small review dashboard

**Out of scope:** real bank APIs (SWIFT/MT940/CAMT), payment initiation, tax/VAT logic, credit notes, multi-tenant SaaS, ML models (may appear only as future work).

**What makes it academically strong:** (1) blocking vs. naive O(P×I) with measured comparison; (2) labelled synthetic dataset with precision/recall/FPR per match category; (3) ledger + DB-enforced invariants + concurrency/restart tests; (4) explainable, versioned rule map with ablation study (which rules contribute how much); (5) honest benchmark methodology.

## 7. Acceptance criteria

**Correctness**
- AC-1: Re-importing the same bank file creates 0 new bank transactions.
- AC-2: Running the same reconciliation twice (or restarting a failed run) produces no additional allocations or ledger entries.
- AC-3: Σ allocations for a payment ≤ payment amount; Σ allocations for an invoice ≤ invoice amount (checked by DB constraint/trigger or verified invariant query).
- AC-4: Every decision has stored evidence and reason codes; every ledger entry links to an allocation and an audit event.
- AC-5: On the labelled dataset, **auto-match false-positive rate ≤ target** (proposal: ≤ 0.5%; to be agreed), and every wrong auto-match is categorised in the report.
- AC-6: Ambiguous equal-score candidates are never auto-matched.
- AC-7: Two concurrent runs over the same data yield the same final state as one run, with no double allocation.

**Performance — precise interpretation (proposed)**
> "10,000 accounts" = **10,000 clients**, with ~**30,000 open invoices** and ~**20,000 inbound bank transactions** (ratios configurable), multi-currency by *grouping* (e.g. EUR/USD/GBP/JPY, matched same-currency only in MVP).
> "10 seconds" = **wall-clock time of the Spring Batch reconciliation job** from launch to `COMPLETED`, **including** reading staged payments, candidate generation, scoring, decision writing, allocation and ledger posting, **excluding** CSV parsing/staging import and JVM/Spring startup, with warm DB and indexes in place.
> Reported also separately: import time, and end-to-end time.
> Hardware spec, PostgreSQL version/config, JVM flags, chunk size, thread count, warm-up run, and ≥5 repetitions (median, p95) are recorded. Result is reported as measured; if the target is missed, bottleneck profile and the achieved figure are reported honestly.

## 8. Ranked feature list

1. Schema + migrations + constraints (money, currency, uniqueness)
2. CSV import → staging → validation → duplicate detection
3. Normalisation library (names, references, dates)
4. Deterministic rules + explanation persistence
5. Candidate generation (blocking) + naive baseline for comparison
6. Weighted scoring, thresholds, conflict handling
7. Allocation + ledger + audit (idempotent)
8. Spring Batch job (restart/retry/skip)
9. Review workflow
10. REST API + OpenAPI
11. Synthetic generator + evaluation metrics
12. Benchmark harness
13. Partial/overpayment edge-case hardening
14. Advanced: multi-invoice, fee tolerance, FX, reversals, partitioning, dashboard

## 9. Questions for the owner (most important first)

1. **Scope of settlement (Q1):** MVP with partial payments + overpayment (recommended), or strictly one payment = one invoice? Is "one payment covers many invoices" required, or acceptable as an advanced extension?
2. **Currency (Q2/Q3):** Same-currency matching only in MVP (recommended), or must FX conversion be included because "multi-currency" is in your course brief?
3. **Performance meaning (Q5):** Does your course brief define "10,000 accounts"? If not, do you accept my interpretation in §7 (10,000 clients / ~30k invoices / ~20k payments, job time excluding file import)?
4. **Database (Q4):** Any university-mandated database? Otherwise PostgreSQL (needs Docker for Testcontainers — is Docker available to you?).
5. **Input (Q1 of §8):** CSV import for bank data + REST for control, OK? Or Excel also?
6. **UI (Q6):** Is a UI required, or is REST API + OpenAPI + DB evidence acceptable (recommended; optional dashboard later)?
7. **Environment:** Your development machine specs (CPU/RAM/OS) and whether you'll use Maven or Gradle (default: Maven).
8. **Constraints:** Deadline, supervisor requirements (report length, required diagrams), and your Java/Spring experience level so I can pitch the explanations correctly.

## Milestone log
- **M0** — user confirmed `mvn verify` + health UP (owner-reported).
- **M1** — written 2026-11-07: Money, CurrencyUnits, NameNormalizer, ReferenceNormalizer, Levenshtein, JaroWinkler, TokenSetSimilarity + JUnit tests. Verified here only with a plain-Java harness (JUnit/Maven unavailable in the sandbox); owner must run `mvn test`.
  - Bugs found by the harness and fixed: dotted abbreviations ("S.A." split into two tokens); invoice numbers with <4 digits counted as EXACT evidence.
  - Design consequences: invoice numbers with <4 digits can never be reference evidence (engine uses other signals); token-set Jaro-Winkler gives "ACME" vs "ACME HOLDINGS" = 0.86, so the fuzzy name threshold must stay ≥ 0.92 (M6) and fuzzy name never auto-matches alone.

- **M2–M13** — written 2026-11-07..09. Engine verified with unit tests and a labelled evaluation (precision 100 %, recall 85.9 % at threshold 75 on seed 42; 5 other seeds 85.4–86.5 %). SQL migrations applied to PostgreSQL 16 with 26 constraint checks and a real concurrent-race test. Spring layers independently reviewed: 13 defects fixed (multi-catch compile error, restart via JobRepository/JobOperator.restart, failsafe plugin missing, benchmark load constraint, import race, NPE in review approval, etc.).
  - Known limitations: see docs/DEFENCE_QA.md Q12. Open question for owner: none blocking.
- **2026-11-10** — `java.version` set to 21 (owner has JDK 21.0.11; fallback anticipated in D5). Code uses no Java 22+ features.
- **2026-11-12** — First end-to-end DB benchmark (10,000 clients / 20,000 payments, Windows + Docker, 4 CPUs): 141 s, invariants clean, target NOT met (baseline saved in docs/benchmark-results). Cause: ~10 database round trips per decision. Fix (D17): PagePoster posts a whole page with set-based SQL inside a savepoint and falls back to the per-decision PostingService on any deviation (same conditional UPDATEs, same constraints); pages are posted by 4 parallel threads (disjoint clients); step-1 client updates are one unnest UPDATE per chunk. SQL verified on PostgreSQL 16 (two payments on one invoice, ledger running balance, invariants clean); Java side awaiting `mvn verify` + re-benchmark.
- **2026-11-13** — Round 1 of the speed fix measured: 141 s -> 28.5 s (10,000 clients, 20,000 payments; 85 pages, 0 fallbacks, invariants clean). Remaining hotspots: step 1 (12.5 s, unprofiled) and database posting (43.7 thread-seconds on 4 threads). Round 2 (D18): multi-row INSERT for evidence/review/audit, ledger written as one INSERT..SELECT over a VALUES list (was one round trip per row), step-1 timing counters, modest PostgreSQL tuning in docker-compose (shared_buffers 512MB, max_wal_size 2GB; fsync/synchronous_commit unchanged). SQL verified on PG16; Java awaiting mvn verify + re-benchmark.
- **2026-11-13 (later)** — Round-2 benchmark run FAILED its own invariant check: LEDGER_BALANCE_MISMATCH on invoices with several allocations in one page. Cause: the multi-row ledger INSERT..SELECT..JOIN did not preserve row order, so the highest ledger id was not the lowest running balance. Fix: explicit `ord` column + `ORDER BY v.ord`; regression test PagePosterIT. This is the invariant checker doing its job (D-evidence for the defence: it caught an optimisation bug the unit tests missed). Timing of that invalid run (44 s) is NOT used as a result. A benchmark counts only if status COMPLETED and invariants clean.
- **2026-11-13 (final perf)** — Valid runs after the ledger-order fix: 28.4 s and 29.3 s (baseline 141 s, 5x faster; target 10 s NOT met on this laptop). Spread ~3 %, so noise is small; internet connection is irrelevant (everything runs on localhost). Bottleneck = database writes (engine 2.4 s of ~29 s). Performance work is FROZEN here; remaining ideas listed as future work: persist client resolution inside the step-2 payment UPDATE (removes ~8 s of step 1), drop the per-decision audit_event row (decision+evidence already immutable), COPY-based loading, partitioned step across several DB connections, stronger database hardware. Priority moves to the web UI and demo data.
