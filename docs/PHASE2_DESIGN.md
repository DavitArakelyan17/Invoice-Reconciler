# PHASE 2 — ARCHITECTURE AND DESIGN
Automated B2B Invoice Reconciler · status: DRAFT for owner approval · no code yet

## 0. Resolved Phase 1 questions (delegated to architect, aimed at maximum defensible depth)

| Q | Decision | Why it scores well |
|---|---|---|
| Q1 | MVP = 1 payment → 1 invoice **plus partial payments and overpayment**. "1 payment → many invoices" is **Milestone 9** (bounded, tested). | Real financial depth without risking the core |
| Q2/3 | Core engine same-currency. **FX is Milestone 10**: schema designed now (`fx_rate`), implemented after core is green. Cross-currency pairs are never matched silently — they get `CURRENCY_MISMATCH` → review. | "Multi-currency" in the brief is honoured; scope risk controlled |
| Q5 | 10,000 clients, ~30,000 open invoices, ~20,000 payments; clock = batch job wall time, excl. file import and JVM start. Also report **scaling ladder** 1k / 5k / 10k / 50k clients and end-to-end time. | Honest, precise, shows scalability |
| Q4 | PostgreSQL 17+ (verify at scaffold) via Docker Compose; Testcontainers for tests. | Real constraints/locking, reproducible |
| Input | CSV (bank), CSV + REST (clients/invoices), REST for control. | Sufficient; Excel adds no insight |
| UI | None in MVP; OpenAPI/Swagger UI is the demo surface. Optional 1-page dashboard last. | Effort goes into the engine |
| Build | Maven, Docker Compose, GitHub Actions CI. | Standard, reproducible |
| Q7/8 | Unknown hardware/deadline → benchmark script records CPU/RAM/OS automatically; plan is milestone-sized so it can be cut. | — |

**Versions (justified; confirm patch numbers at scaffold time)**
- **Java 25 (LTS)** — current LTS line; records, sealed types, pattern-matching `switch` make the decision/outcome model compact and exhaustive. (Java 21 is the fallback if your university machines lack 25.)
- **Spring Boot 4.0.x** with **Spring Batch 6.0.x** — current stable generation (Batch 6.0.4 released June 2026). Boot 4 ships Spring Framework 7 and a newer Hibernate/Jackson baseline; I will verify the exact BOM and migration notes when generating the POM rather than assume them.
- **PostgreSQL**, **Flyway** (migrations), **JdbcTemplate/`NamedParameterJdbcTemplate` for the batch hot path**, **Spring Data JPA** only for the CRUD/read side. Rationale: batch writes need set-based SQL and conditional updates; JPA is simpler for the API. (Standard Spring either way — no extra ORM libraries.)
- Libraries beyond Spring: **Testcontainers** (real PostgreSQL in tests), **springdoc-openapi** (API docs), **Micrometer** (metrics, part of Boot). Jaro-Winkler and Levenshtein are **implemented by hand (~60 lines)** so you can defend them; no similarity library needed. Optional: JMH not needed — a custom benchmark runner is clearer.

Sources: [Spring Batch 6.0.4 announcement](https://spring.io/blog/2026/06/10/spring-batch-6-0-4-and-5-2-6-available-now/), [Spring Batch 6.0.0 GA](https://spring.io/blog/2025/11/19/spring-batch-6-0-0-ga/).

---

## 1. Architecture choice: modular monolith

One deployable Spring Boot app, one PostgreSQL database, internal modules with enforced package boundaries (ArchUnit test). Microservices rejected: ledger integrity needs one ACID transaction; solo project; no scaling argument.

```mermaid
flowchart LR
  subgraph API[REST API layer]
    C1[ImportController] --- C2[RunController] --- C3[ReviewController] --- C4[QueryController]
  end
  subgraph APP[Application services]
    IMP[ImportService] ; RUN[RunService] ; REV[ReviewService]
  end
  subgraph ENG[Reconciliation engine - pure Java, no Spring/DB]
    NORM[Normalizer] --> BLK[CandidateGenerator]
    BLK --> RULES[RuleEvaluator] --> SCORE[Scorer] --> DEC[DecisionPolicy] --> ALLOC[Allocator]
    SIM[Similarity: JaroWinkler / Levenshtein] --> RULES
  end
  subgraph BATCH[Spring Batch]
    J[reconciliationJob] --> S1[resolveClientStep] --> S2[reconcileClientStep]
  end
  subgraph LEDGER[Ledger & audit]
    POST[PostingService] ; AUD[AuditService]
  end
  DB[(PostgreSQL)]
  C1-->IMP-->DB
  C2-->RUN-->J
  S2-->ENG
  S2-->POST-->DB
  POST-->AUD-->DB
  C3-->REV-->POST
  C4-->DB
```

**Key design idea (defence point #1):** the **engine is a pure, deterministic Java library** (input: a client's open invoices + unreconciled payments + rule config; output: decisions with evidence). No database inside it. This makes it unit-testable with thousands of cases, benchmarkable in isolation, and keeps Spring Batch a thin orchestration layer.

### Package layout
```
com.example.reconciler
 ├─ common/        Money, CurrencyUnits, Clock, ids
 ├─ domain/        Client, Invoice, BankTransaction, Allocation, LedgerEntry, enums, records
 ├─ imports/       CsvBankImporter, StagingValidator, DuplicateDetector, ImportService
 ├─ engine/
 │   ├─ normalize/ NameNormalizer, ReferenceNormalizer
 │   ├─ similarity/ JaroWinkler, Levenshtein, TokenSetSimilarity
 │   ├─ candidate/ CandidateGenerator
 │   ├─ rules/     Rule (interface), RuleResult, RuleSet, built-in rules
 │   ├─ scoring/   Scorer, ConfidenceBand, DecisionPolicy
 │   └─ allocation/ Allocator (partial, overpay, later multi-invoice)
 ├─ ledger/        PostingService, LedgerRepository, AuditService
 ├─ batch/         ReconciliationJobConfig, steps, reader/processor/writer, listeners
 ├─ review/        ReviewService, ReviewCase
 ├─ api/           controllers, DTOs, error handling
 ├─ config/        properties, rule-config loading, security
 └─ bench/         SyntheticDataGenerator, EvaluationHarness, BenchmarkRunner (separate profile)
```
Dependency rule: `engine` depends on nothing but `common` + `domain` records; `batch`/`ledger`/`api` depend on `engine`, never the reverse.

---

## 2. Data model

**Money storage:** `*_minor BIGINT` (integer minor units) + `currency CHAR(3)`. Java `Money(BigDecimal amount, Currency currency)` converts at the boundary using `Currency.getDefaultFractionDigits()` (JPY 0, EUR 2, KWD 3) with an explicit `RoundingMode.HALF_EVEN`. Why: exact integer arithmetic in SQL conditional updates, no scale bugs, CHECK constraints are trivial. All calculation in Java is `BigDecimal`; never `double`. Every table with money also has `currency` and, on child rows, a CHECK/FK-enforced equality with the parent currency.

```mermaid
erDiagram
  CLIENT ||--o{ CLIENT_ALIAS : has
  CLIENT ||--o{ CLIENT_BANK_ACCOUNT : has
  CLIENT ||--o{ INVOICE : owes
  BANK_IMPORT_BATCH ||--o{ BANK_TRANSACTION_STAGING : stages
  BANK_IMPORT_BATCH ||--o{ BANK_TRANSACTION : promotes
  RECONCILIATION_RUN ||--o{ MATCH_DECISION : produces
  BANK_TRANSACTION ||--o{ MATCH_DECISION : "decided by"
  MATCH_DECISION ||--o{ MATCH_EVIDENCE : explains
  MATCH_DECISION ||--o{ ALLOCATION : "results in"
  INVOICE ||--o{ ALLOCATION : receives
  BANK_TRANSACTION ||--o{ ALLOCATION : funds
  ALLOCATION ||--|| LEDGER_ENTRY : posts
  MATCH_DECISION ||--o| REVIEW_CASE : "may open"
  REVIEW_CASE ||--o{ REVIEW_RESOLUTION : "closed by"
  RULE_CONFIG_VERSION ||--o{ RULE_WEIGHT : contains
  RECONCILIATION_RUN }o--|| RULE_CONFIG_VERSION : uses
  AUDIT_EVENT }o--o| RECONCILIATION_RUN : "may reference"
  FX_RATE
```

### Tables (essential columns, keys, constraints)

| Table | Columns (abridged) | Constraints / indexes |
|---|---|---|
| `client` | id PK, code UNIQUE, legal_name, name_norm | idx(name_norm) |
| `client_alias` | id, client_id FK, alias, alias_norm | UNIQUE(client_id, alias_norm); idx(alias_norm) |
| `client_bank_account` | id, client_id FK, iban_or_account | UNIQUE(iban_or_account) |
| `invoice` | id, client_id FK, invoice_no, invoice_no_norm, issue_date, due_date, original_minor, outstanding_minor, currency, status, version | UNIQUE(client_id, invoice_no); CHECK(original>0); **CHECK(0 ≤ outstanding ≤ original)**; idx(client_id, currency, status); idx(invoice_no_norm); status ∈ OPEN/PARTIALLY_PAID/PAID/CANCELLED |
| `bank_import_batch` | id, source_file_name, file_sha256, imported_at, row_count, rejected_count, status | **UNIQUE(file_sha256)** → re-uploading same file is a no-op (AC-1) |
| `bank_transaction_staging` | id, batch_id FK, line_no, raw_json, parse_status, reject_reason | UNIQUE(batch_id, line_no) |
| `bank_transaction` | id, batch_id FK, bank_txn_id, bank_account, payer_name, payer_name_norm, reference_text, reference_norm, booking_date, value_date, amount_minor, currency, content_hash, status (UNRECONCILED / MATCHED / PARTIALLY_ALLOCATED / REVIEW / UNMATCHED), unallocated_minor, version | **UNIQUE(bank_account, bank_txn_id)**; **UNIQUE(content_hash)** fallback duplicate guard; CHECK(amount>0 for MVP); CHECK(0 ≤ unallocated ≤ amount); idx(status, value_date) |
| `rule_config_version` / `rule_weight` | version, created_by, created_at, thresholds; rule_code, weight, enabled | immutable once referenced by a run |
| `reconciliation_run` | id, job_execution_id, started/finished, status, rule_config_version FK, counts, `scope_key` | **partial UNIQUE INDEX (scope_key) WHERE status='RUNNING'** → only one active run per scope |
| `match_decision` | id, run_id FK, payment_id FK, outcome, score, band, primary_invoice_id, reason_codes TEXT[], decided_by (ENGINE / user), created_at | **UNIQUE(run_id, payment_id)**; idx(payment_id) |
| `match_evidence` | id, decision_id FK, invoice_id, rule_code, points, detail_json (inputs, similarity values, diffs) | idx(decision_id) |
| `allocation` | id, payment_id FK, invoice_id FK, decision_id FK, amount_minor, currency, **idempotency_key UNIQUE** (= `payment_id:invoice_id:decision_id`), created_at | CHECK(amount>0); FK currency equality via composite FK |
| `ledger_entry` | id, allocation_id FK UNIQUE, client_id, invoice_id, entry_type (PAYMENT_APPLIED / REVERSAL), amount_minor, currency, balance_after_minor, created_at | **append-only**: no UPDATE/DELETE grant + trigger that raises on update/delete |
| `review_case` | id, decision_id FK UNIQUE, status (OPEN/RESOLVED), priority, created_at | idx(status) |
| `review_resolution` | id, case_id FK, action (APPROVE_CANDIDATE / REJECT / MANUAL_ALLOCATE), chosen_invoice_id, resolved_by, note, resolved_at | |
| `audit_event` | id, ts, actor, event_type, entity_type, entity_id, run_id, payload_json, prev_hash, hash | append-only trigger; hash chain (tamper-evidence, optional stretch) |
| `fx_rate` *(M10)* | id, base_ccy, quote_ccy, rate NUMERIC(24,12), effective_at, source, retrieved_at | UNIQUE(base, quote, effective_at, source) |

**Invariants enforced in the database (defence point #2)**
- I1: `0 ≤ invoice.outstanding ≤ original` (CHECK).
- I2: `0 ≤ payment.unallocated ≤ amount` (CHECK).
- I3: Σ allocation per payment ≤ payment amount; Σ per invoice ≤ original — guaranteed because allocations are only created together with the conditional UPDATEs in I1/I2 (same transaction); verified by a consistency SQL query in tests and a post-run reconciliation check.
- I4: one decision per (run, payment); one ledger entry per allocation; allocation idempotency key unique.
- I5: ledger and audit tables reject UPDATE/DELETE.
- I6: `invoice.outstanding = original − Σ allocations` (verified invariant query, run after every test/benchmark).

---

## 3. Reconciliation workflow

```mermaid
sequenceDiagram
  actor Op as Operator
  participant API
  participant RS as RunService
  participant JL as JobLauncher
  participant S1 as Step1 resolveClient
  participant S2 as Step2 reconcileClient
  participant ENG as Engine (pure)
  participant DB as PostgreSQL
  Op->>API: POST /runs {ruleConfigVersion, scope}
  API->>RS: start
  RS->>DB: INSERT run (RUNNING) — partial unique index blocks concurrent run
  RS->>JL: launch job (async TaskExecutor) → 202 + runId
  JL->>S1: read UNRECONCILED payments (paged)
  S1->>DB: set payment.client_id (bank account → alias → invoice-no in reference)
  JL->>S2: read client work-units (client_id keyset pages)
  loop chunk of N clients (one transaction)
    S2->>DB: bulk load open invoices + unreconciled payments for the N clients
    S2->>ENG: decide(workUnit, ruleConfig)
    ENG-->>S2: decisions + evidence + planned allocations
    S2->>DB: INSERT decisions/evidence; claim payment (UPDATE…WHERE status=UNRECONCILED);<br/>conditional UPDATE invoice (outstanding>=amt); INSERT allocation+ledger+audit
  end
  JL->>RS: afterJob: finalize run counts, status
  Op->>API: GET /runs/{id}/summary
```

**Per-client work unit (defence point #3).** Payments only compete for the invoices of *their own client*. Therefore the chunk item is "one client + their open invoices + their unreconciled payments". This (a) removes the O(P×I) comparison entirely, (b) makes in-memory allocation consistent inside one item (later payments see earlier allocations), and (c) makes **partitioning by client ID conflict-free** later. Payments whose client cannot be resolved are `UNMATCHED` (or `REVIEW_REQUIRED` if the name/ref gives ≥2 plausible clients).

---

## 4. Matching strategy

### 4.1 Normalisation (deterministic, unit-tested)
- Names: Unicode NFKD → strip diacritics → upper-case → remove punctuation → collapse whitespace → drop **legal suffixes from a configurable list** (LTD, LIMITED, GMBH, LLC, INC, SA, BV…) only for the *comparison key*; original kept.
- References: upper-case, strip punctuation, extract **invoice-number tokens** by pattern (`INV[-\s]?\d{4}[-\s]?\d+` generalised via configurable regex), plus digit-only fallback token.
- Dates: ISO-8601 and configured formats; invalid → reject in staging. Amounts: parsed with `BigDecimal`, scale checked against currency minor units; excess precision → reject (no silent rounding).

### 4.2 Candidate generation (blocking)
For payment *p* of resolved client *c*: candidates = open invoices of *c* with `currency = p.currency`. Extra recall path: reference-token index lookup `invoice_no_norm` across clients when client unresolved. **Cap:** top-K (default 20) by cheap pre-score; if truncated, flag `CANDIDATE_CAP_HIT` in evidence (reported in evaluation).
Trade-off: blocking on client risks missing a payment sent under the wrong client name → mitigated by the reference-token path and by sending unresolved payments to review, not dropping them.

### 4.3 Rule map ("ontology" layer) — configurable, versioned
| Rule code | Type | Default points | Evidence stored |
|---|---|---|---|
| `REF_INVOICE_NO_EXACT` | deterministic | 40 | matched token |
| `REF_INVOICE_NO_NEAR` | fuzzy (Levenshtein ≤1 on digits, same length) | 18 | edit distance |
| `AMOUNT_EXACT` | deterministic | 30 | diff = 0 |
| `AMOUNT_PARTIAL_PLAUSIBLE` | deterministic | 12 | payment < outstanding |
| `AMOUNT_WITHIN_FEE_TOLERANCE` | config-gated | 20 | shortfall |
| `CLIENT_ACCOUNT_KNOWN` | deterministic | 15 | account id |
| `NAME_EXACT_NORM` | deterministic | 18 | norm strings |
| `NAME_FUZZY` | fuzzy (Jaro-Winkler ≥ 0.92 on token-sorted key) | 10 (scaled by similarity) | similarity value |
| `DATE_IN_WINDOW` | deterministic | 8 | days from due date |
| `DATE_OUTSIDE_WINDOW` | penalty | −10 | days |
**Hard constraints (candidate eliminated, not scored):** currency mismatch (`CURRENCY_MISMATCH`→review), invoice CANCELLED/PAID, payment amount > 0 required.
**Algorithm choice:** Jaro-Winkler favours shared prefixes and short strings — suited to company names; Levenshtein for short numeric references. Both explainable as a single number plus the compared strings. Neither alone is ever sufficient (rule below).

### 4.3b Score and decision policy
`score = clamp(Σ points, 0, 100)`.
`AUTO_MATCH` requires **all** of:
1. score ≥ `T_auto` (default 85);
2. **≥ 2 independent signal groups** among {identifier: ref/account, amount, name, date}, and **at least one must be identifier or exact amount** — name+date alone can never auto-match;
3. **margin**: best score − second-best candidate ≥ `δ` (default 15) — ties/near-ties → `REVIEW_REQUIRED` with `AMBIGUOUS_CANDIDATES`;
4. allocation feasible (invoice outstanding ≥ allocated amount at write time).
`REVIEW_REQUIRED`: 50 ≤ score < `T_auto`, or conditions 2–3 fail.
`UNMATCHED`: no candidate ≥ 50 / client unresolved.
Outcome refinements via the Allocator: `PARTIAL_MATCH` (payment < outstanding → allocate payment, invoice → PARTIALLY_PAID, residual shown); `OVERPAYMENT` (payment > outstanding → allocate outstanding, remainder stays `unallocated_minor` as client credit, flagged).
Thresholds are the false-positive control; the evaluation sweeps them to produce a precision/recall curve (a strong report figure).

### 4.4 Pseudocode
```
decide(workUnit, cfg):
  invoices = workUnit.openInvoices (mutable remaining map)
  for p in payments sorted by (valueDate, id):                 # deterministic
     cands = candidateGenerator.topK(p, invoices, cfg.K)
     scored = [ evaluate(p, inv, cfg.rules) for inv in cands if hardConstraintsOk ]
     sort scored desc; best, second = scored[0], scored[1]
     outcome = policy(best, second, cfg)                        # §4.3b
     if outcome in {AUTO_MATCH}: amt = min(p.unallocated, remaining[best.inv]); remaining[best.inv] -= amt; p.unallocated -= amt
     emit Decision(p, outcome, best.score, band, reasonCodes, evidence=scored)
```
**Complexity:** naive = O(P·I). Blocked = O(Σ_c p_c · min(i_c, K)) ≈ O(P·k̄) where k̄ = avg open invoices per client (~3 in the benchmark), plus O(P log) for index lookups and O(P log P) sorting per client. A naive baseline is implemented for the comparison chart.

---

## 5. Financial rules, idempotency, transactions, locking

- **Granularity:** decision per payment; settlement per invoice; client balance = Σ open outstanding − unallocated credit (a view).
- **Partial payment:** allowed; invoice `PARTIALLY_PAID`. **Overpayment:** excess stays as client credit, never auto-refunded. **Fees/reversals/refunds/chargebacks:** MVP detects negative amounts and sends to review (`NEGATIVE_AMOUNT`); fee tolerance config-gated (M9+); reversal posting is future work, documented as out of scope.
- **Duplicate imports:** file hash + (account, bank_txn_id) + content-hash unique constraints.
- **Ledger:** append-only; corrections are new `REVERSAL` entries, never edits.
- **Rounding:** `HALF_EVEN` at currency minor unit; allocations are integer minor units so no rounding in splits.
- **Transaction boundary:** one chunk = one DB transaction containing: decisions, evidence, claims, invoice updates, allocations, ledger, audit. All-or-nothing.
- **Idempotency:** (1) payment claim `UPDATE … WHERE status='UNRECONCILED'` (0 rows → skip); (2) `allocation.idempotency_key` UNIQUE; (3) `UNIQUE(run_id, payment_id)`; (4) reprocessing a restarted chunk finds payments already claimed and skips them.
- **Concurrency:** optimistic conditional updates (`SET outstanding = outstanding − :a, version = version+1 WHERE id=:id AND outstanding >= :a`); 0 rows updated → allocation conflict → decision downgraded to `REVIEW_REQUIRED/ALLOCATION_CONFLICT`, evidence retained. One active run per scope via partial unique index + Spring Batch's identical-parameters guard. Pessimistic `SELECT … FOR UPDATE SKIP LOCKED` considered for partition workers; rejected for the baseline (conditional updates are simpler and sufficient).

---

## 6. REST API (base `/api/v1`, JSON, OpenAPI at `/swagger-ui`)

| Method & path | Purpose |
|---|---|
| `POST /clients`, `GET /clients` | register / list clients (+aliases) |
| `POST /invoices`, `POST /invoices/import` (CSV), `GET /invoices?clientId=&status=` | invoices |
| `POST /bank-imports` (multipart CSV) → `201` batch summary (`accepted`, `rejected`, `duplicates`) | import to staging + promote valid rows |
| `GET /bank-imports/{id}`, `GET /bank-imports/{id}/rejects` | import result |
| `POST /runs` → `202 {runId}` | start reconciliation (409 if scope already running) |
| `GET /runs/{id}`, `GET /runs/{id}/summary` | status, counts by outcome, duration, throughput |
| `GET /decisions?runId=&outcome=` ; `GET /decisions/{id}` | decision with full explanation |
| `GET /review-cases?status=OPEN` ; `POST /review-cases/{id}/resolution` | work the queue |
| `GET /accounts/{clientId}/balance`, `GET /invoices/{id}/ledger` | balances and ledger history |
| `GET /audit-events?entityType=&entityId=&runId=` | audit trail |
| `GET /rule-configs`, `POST /rule-configs` (new immutable version) | tune rules |

Example decision response:
```json
{
  "decisionId": 4812, "runId": 17, "paymentId": 90231,
  "outcome": "AUTO_MATCH", "score": 93, "band": "HIGH",
  "allocations": [{"invoiceNo": "INV-2026-0042", "amount": "1250.00", "currency": "EUR", "residual": "0.00"}],
  "reasonCodes": ["REF_INVOICE_NO_EXACT", "AMOUNT_EXACT", "NAME_FUZZY"],
  "evidence": [
    {"rule": "REF_INVOICE_NO_EXACT", "points": 40, "detail": {"token": "INV20260042"}},
    {"rule": "AMOUNT_EXACT", "points": 30, "detail": {"diff": "0.00"}},
    {"rule": "NAME_FUZZY", "points": 9, "detail": {"payer": "ACME LTD.", "client": "ACME LIMITED", "jaroWinkler": 0.94}}
  ],
  "runnerUpScore": 31, "ruleConfigVersion": 3, "decidedBy": "ENGINE"
}
```
Errors: RFC 7807 problem+json. Review resolution request: `{"action":"APPROVE_CANDIDATE","invoiceId":123,"note":"confirmed with client"}`; it posts allocation + ledger exactly like an auto-match with `decided_by = user`.

---

## 7. Batch job design

- **Job** `reconciliationJob`; parameters: `runId` (identifying), `ruleConfigVersion`, `scope`. Same `runId` = restart of the same instance.
- **Step 1 `resolveClientStep`** (chunk 1000): reader = JDBC paging of UNRECONCILED payments without `client_id`; processor = `ClientResolver` (bank account → reference invoice-number → alias exact → alias fuzzy; ≥2 plausible clients ⇒ unresolved + reason `AMBIGUOUS_CLIENT`); writer = batch UPDATE.
- **Step 2 `reconcileClientStep`** (chunk = N clients, default 100, tuned in benchmark): reader = keyset-paginated client IDs with work to do (`JdbcCursorItemReader`/paging; keyset on `client_id` for restartability); processor = bulk-load + `engine.decide`; writer = single transaction as in §5.
- **Step 3 `finalizeRunStep`**: counts, invariant check (I6) result stored in the run summary.
- **Fault tolerance:** `retry` (3×, backoff) on transient `DeadlockLoserDataAccessException`/`CannotAcquireLockException`; **skip** only on `DecisionEngineException` for a single client (logged, client sent to review with reason `ENGINE_ERROR`) up to a skip limit; any DB integrity error = fail fast.
- **Restart:** `JobRepository` metadata (PostgreSQL) stores the reader position; because writes are idempotent (§5), a chunk replayed after a crash cannot double-post. Tested by killing the job mid-run (fault-injection listener) and restarting.
- **Async:** `POST /runs` launches via `TaskExecutorJobLauncher` and returns 202.
- **Parallelism (M11):** `Partitioner` splitting `client_id` ranges to N worker threads; correctness argument = partitions touch disjoint invoice sets; benchmarked against the single-thread baseline.

---

## 8. Security, logging, monitoring, performance

- **Security:** Spring Security with HTTP Basic + roles `OPERATOR`, `REVIEWER`, `AUDITOR`(read-only); parameterised SQL only; CSV size/row limits and strict parsing; no payer PII in INFO logs; DB user for the app has no UPDATE/DELETE on ledger/audit.
- **Logging:** structured logs with MDC `runId`, `clientId`; decision summaries at DEBUG.
- **Metrics (Micrometer + `/actuator`):** `recon.decisions{outcome}`, `recon.run.duration`, `recon.payments.per.second`, `recon.allocation.conflicts`, `recon.candidates.cap_hit`.
- **Performance strategy:** correctness first; benchmark runner (separate profile) regenerates a seeded dataset, runs warm-up + ≥5 timed repetitions, records hardware/JVM/PG settings, outputs median/p95 and a CSV. Profile before tuning (candidates: bulk loading, JDBC batch size, index set, chunk size, `synchronous_commit` — only if documented as a benchmark-only setting and reported as such). Report compares naive vs blocked vs partitioned.
- **Evaluation:** generator emits ground-truth labels per payment (exact, name-variant, ref-typo, partial, overpay, multi-invoice, ambiguous-twin, wrong-currency, duplicate, no-match). Metrics: precision/recall/FPR for AUTO_MATCH, auto/review/unmatched rate, per-category breakdown, rule ablation, threshold sweep.

---

## 9. Defence-ready design arguments (summary)
1. Engine is pure and deterministic; Spring Batch only orchestrates.
2. Safety asymmetry: precision on AUTO_MATCH over recall; ambiguity → human.
3. Client work-unit blocking removes O(P×I) and makes parallelism safe.
4. Invariants live in the database, not only in code.
5. Everything explainable from stored evidence under a versioned rule config.
6. Performance claims backed only by a documented, repeatable benchmark.

## 10. Open items for your approval
- Confirm the resolved decisions in §0 (esp. FX = Milestone 10, multi-invoice = Milestone 9).
- Confirm Java 25 is available on your machine (else Java 21).
- Optional: Docker Desktop installed? (needed for PostgreSQL/Testcontainers).
