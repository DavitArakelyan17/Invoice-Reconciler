# PHASE 3 — IMPLEMENTATION PLAN
Status: DRAFT for owner approval · no code until approved · base package `com.example.reconciler` (rename to your own)

**Working rules for every milestone:** one milestone per session · tests first for engine code · `./mvnw verify` must be green before moving on · after each milestone run the invariant query script `sql/invariants.sql` (from M3 on) · update `PROJECT_NOTES.md` · commit with message `M<n>: <title>` · never change an earlier public interface without a note in the decision log.

**Commands used throughout:** `docker compose up -d` (PostgreSQL) · `./mvnw verify` (unit + Testcontainers integration) · `./mvnw spring-boot:run` · `./mvnw -Pbench verify` (benchmark profile).

---

## M0 — Project skeleton and CI
- **Goal:** runnable Spring Boot 4 / Java 25 app, PostgreSQL via Docker, Flyway wired, CI green. Rationale: every later milestone depends on a reproducible build.
- **Files:** `pom.xml`, `mvnw`, `docker-compose.yml`, `src/main/resources/application.yml`, `ReconcilerApplication`, `src/test/.../AbstractPostgresIT` (Testcontainers base class), `.github/workflows/ci.yml`, `README.md`, `.gitignore`.
- **Responsibilities:** `pom.xml` pins versions via the Boot BOM; `application.yml` has datasource, Flyway, batch schema init, actuator; `AbstractPostgresIT` starts a shared container.
- **Dependencies:** spring-boot-starter-web, -batch, -jdbc, -data-jpa, -validation, -actuator, -security, flyway-core + flyway-database-postgresql, postgresql driver, springdoc-openapi, testcontainers (postgresql, junit-jupiter), ArchUnit.
- **Tests:** context-loads test; Flyway applies baseline against a real container.
- **Done when:** `./mvnw verify` passes locally and in CI; app starts and `/actuator/health` is UP.
- **Avoid:** mixing Java/Boot versions by hand (use the BOM); H2 for tests (behaviour differs from PostgreSQL).

## M1 — Money, currency and normalisation foundations (pure Java)
- **Goal:** the financial and text primitives everything uses. Rationale: money bugs are the worst bugs; get them provably right first.
- **Files:** `common/Money`, `common/CurrencyUnits`, `engine/normalize/NameNormalizer`, `ReferenceNormalizer`, `engine/similarity/Levenshtein`, `JaroWinkler`, `TokenSetSimilarity`; matching tests.
- **Responsibilities:** `Money` = immutable (BigDecimal, Currency), converts to/from minor units with `HALF_EVEN`, rejects excess scale and currency mixing (throws); `CurrencyUnits` wraps `Currency.getDefaultFractionDigits`; normalizers per design §4.1; similarity functions return a value in [0,1] and are deterministic.
- **Tests:** JPY/EUR/KWD conversions; add/subtract currency mismatch throws; property-style tests (symmetry, identity, bounds) for similarity; known Jaro-Winkler reference pairs (e.g. MARTHA/MARHTA ≈ 0.961); Unicode/diacritic/legal-suffix cases.
- **Done when:** ≥95% branch coverage on these classes; no `double`/`float` for money anywhere (checked by an ArchUnit/grep test).
- **Avoid:** `new BigDecimal(double)`; using `equals` instead of `compareTo` on BigDecimal; locale-dependent upper-casing (use `Locale.ROOT`).

## M2 — Database schema (Flyway) and constraints
- **Goal:** the full relational schema from Phase 2 §2 with every constraint and index. Rationale: invariants must live in the DB.
- **Files:** `db/migration/V1__core.sql` (client, alias, bank account, invoice), `V2__bank_import.sql`, `V3__reconciliation.sql` (run, decision, evidence, allocation, ledger, review), `V4__audit_and_immutability.sql` (append-only triggers), `V5__rule_config.sql`; `sql/invariants.sql`; `SchemaConstraintsIT`.
- **Tests:** each constraint proven by an attempt that must fail: negative amount, outstanding > original, duplicate `(bank_account, bank_txn_id)`, duplicate file hash, second RUNNING run in same scope, UPDATE/DELETE on ledger/audit, currency mismatch between allocation and invoice.
- **Done when:** all constraint tests pass; migrations apply on empty DB and are never edited afterwards (new `V` for changes).
- **Avoid:** editing an applied migration; enforcing rules only in Java.

## M3 — Domain model and repositories
- **Goal:** Java records/entities and data access for clients, invoices, bank transactions, config versions.
- **Files:** `domain/*` (records + enums `InvoiceStatus`, `PaymentStatus`, `Outcome`, `Band`), `config/RuleConfig` (+ loader), `ledger/*Repository` (JdbcTemplate), JPA entities only for read-side API.
- **Tests:** repository tests (Testcontainers): insert/read, optimistic conditional update returns 0 rows when insufficient, bulk-load by client IDs, keyset pagination correctness.
- **Done when:** repository ITs green; `invariants.sql` returns zero violations on a populated DB.
- **Avoid:** JPA lazy-loading in the hot path; N+1 queries (bulk load by `IN`/`ANY(array)`).

## M4 — Import pipeline: CSV → staging → validated → bank_transaction
- **Goal:** safe ingestion with row-level rejection and duplicate detection. Rationale: AC-1.
- **Files:** `imports/CsvBankImporter`, `StagingValidator`, `DuplicateDetector`, `ImportService`, `InvoiceCsvImporter`, `api/ImportController`, DTOs.
- **Responsibilities:** parse with strict `BigDecimal`/date parsing; write every line to staging with status; promote valid rows in one transaction; compute SHA-256 of the file; content hash = hash(account|amount|currency|value_date|reference_norm).
- **Tests:** unit (validator rules: bad currency, 3-decimal EUR, negative, bad date); IT: same file twice ⇒ 0 new rows (AC-1); same txn id in a different file ⇒ duplicate flagged; partial file with bad rows ⇒ good rows imported, rejects listed.
- **Done when:** `POST /bank-imports` works end-to-end with the seed file; rejects endpoint shows reasons; audit events written.
- **Avoid:** loading entire file in memory; silently rounding amounts; dropping rejected rows without a record.

## M5 — Deterministic matching engine (pure Java)
- **Goal:** rules, scorer, decision policy for exact cases with persisted-ready evidence objects.
- **Files:** `engine/rules/Rule`, `RuleResult`, `RuleSet`, `RefInvoiceNoExactRule`, `AmountExactRule`, `ClientAccountKnownRule`, `DateWindowRule`; `engine/scoring/Scorer`, `DecisionPolicy`, `ConfidenceBand`; `engine/Decision` (record with evidence); `engine/ReconciliationEngine`.
- **Tests:** table-driven unit tests (≥40 cases): exact match ⇒ AUTO; amount only ⇒ not AUTO; currency mismatch ⇒ REVIEW; two identical-score invoices ⇒ REVIEW `AMBIGUOUS_CANDIDATES`; determinism (same input ⇒ same output, any payment order).
- **Done when:** engine runs with zero Spring/DB imports (ArchUnit-enforced); every decision carries reason codes.
- **Avoid:** randomness/time inside rules (inject `Clock`); returning only a score without evidence.

## M6 — Fuzzy rules, candidate generation, partial/overpayment allocation
- **Goal:** controlled fuzzy matching and the Allocator.
- **Files:** `engine/candidate/CandidateGenerator`, `NameFuzzyRule`, `RefInvoiceNoNearRule`, `AmountPartialRule`, `engine/allocation/Allocator`, `NaiveCandidateGenerator` (baseline for comparison only).
- **Tests:** name variants (Ltd/Limited, punctuation, word order); reference typos; **false-positive traps** (two clients with similar names, same amount); partial then second partial completes invoice; overpayment leaves credit; candidate cap flag; blocked generator returns same best candidate as naive on a random dataset (property test).
- **Done when:** the traps never AUTO_MATCH incorrectly; allocator never allocates more than `unallocated` or `outstanding` (property test over random sequences).
- **Avoid:** letting fuzzy name alone reach AUTO; mutating shared invoice state across payments out of order.

## M7 — Posting: allocation, ledger, audit (transactional, idempotent)
- **Goal:** turn engine decisions into financial state exactly once.
- **Files:** `ledger/PostingService`, `LedgerRepository`, `AuditService`, `ledger/AllocationConflictException`.
- **Responsibilities:** in one transaction: insert decision+evidence, claim payment, conditional invoice update, insert allocation (idempotency key), ledger entry with `balance_after`, audit event. Conflict ⇒ downgrade decision to REVIEW.
- **Tests:** post twice ⇒ second is a no-op; two threads race on one invoice ⇒ total allocated ≤ outstanding, loser gets `ALLOCATION_CONFLICT`; rollback leaves no partial rows; ledger UPDATE rejected; invariants I1–I6 hold.
- **Done when:** concurrency IT (N=32 threads, repeated 50×) passes; `invariants.sql` clean.
- **Avoid:** read-then-write balance updates; swallowing a 0-row update.

## M8 — Spring Batch job, run lifecycle, REST for runs/decisions
- **Goal:** the full asynchronous run with restartability and the main API.
- **Files:** `batch/ReconciliationJobConfig`, `ResolveClientStep` (reader/processor/writer), `ReconcileClientStep` (reader/processor/writer), `FinalizeRunTasklet`, `RunExecutionListener`, `FaultInjectionListener` (test profile), `review/ReviewService`, `RunService`, controllers (`RunController`, `QueryController`, `ReviewController`), RFC 7807 error handler, OpenAPI annotations.
- **Tests:** end-to-end on seed data; restart after injected failure mid-run ⇒ final state identical to an uninterrupted run (compare via checksum query); duplicate run launch ⇒ 409; retry on injected deadlock; skip policy sends failed client to review; review resolution posts via M7 path; API contract tests (MockMvc).
- **Done when:** AC-1…AC-4, AC-6, AC-7 demonstrated by automated tests; Swagger UI shows all endpoints.
- **Avoid:** non-identifying job parameters (restart creates a new instance); chunk size guesses (measure in M12); business logic inside controllers.

## M9 — Advanced: one payment → many invoices (+ optional fee tolerance)
- **Goal:** bounded multi-invoice allocation, only if M1–M8 are green.
- **Files:** `engine/allocation/MultiInvoiceAllocator` (subset-sum with limit ≤ 6 invoices, exact-amount only; ties ⇒ review), `AmountWithinFeeToleranceRule` (config-gated).
- **Tests:** payment equals sum of 2/3 invoices; two valid subsets ⇒ REVIEW; no amount allocated twice; exceeding limit ⇒ REVIEW.
- **Done when:** property tests show allocation conservation; documented as advanced.
- **Avoid:** unbounded subset search (exponential) — keep the bound and justify it.

## M10 — Advanced: FX
- **Goal:** auditable cross-currency settlement.
- **Files:** `V6__fx.sql`, `fx/FxRate`, `FxRateRepository`, `FxConverter`, `AmountFxExactRule`, evidence fields (rate id, source, effective time).
- **Rules:** rate chosen = latest with `effective_at ≤ payment.value_date` (documented); conversion via `BigDecimal` with explicit scale/`HALF_EVEN`; tolerance band configured; cross-currency never AUTO unless rule enabled and ≥2 signals; realised difference recorded in ledger.
- **Tests:** conversion precision per currency; missing rate ⇒ REVIEW `FX_RATE_MISSING`; stale rate ⇒ review; rate id appears in evidence.
- **Avoid:** inverse-rate rounding errors; using "today's" rate silently.

## M11 — Advanced: partitioned parallel step
- **Goal:** speed-up with proven equivalence.
- **Files:** `batch/ClientRangePartitioner`, partitioned `ReconcileClientStep` master/worker config, thread-pool properties.
- **Tests:** serial vs parallel (2/4/8 threads) produce an identical result checksum; concurrency IT repeats.
- **Done when:** equivalence test green; speed-up measured in M12, not assumed.
- **Avoid:** sharing mutable engine state between workers; more threads than DB connections.

## M12 — Synthetic data, evaluation, benchmark
- **Goal:** the evidence for the report.
- **Files:** `bench/SyntheticDataGenerator` (seeded, ground-truth label per payment, categories: exact, name-variant, ref-typo, partial, overpay, multi-invoice, ambiguous-twin, wrong-currency, duplicate-import, no-match), `EvaluationHarness` (precision/recall/FPR, rates, per-category table, threshold sweep, rule ablation), `BenchmarkRunner`, `scripts/run-benchmark.sh`, `docs/benchmark-results/*.csv` (generated, never hand-edited).
- **Benchmark protocol:** record CPU/RAM/OS/JDK/PG version/config; 1 warm-up + ≥5 timed runs; fixed seed; sizes 1k/5k/10k/50k clients; report median and p95 of job wall time, and separately import and end-to-end time; compare naive vs blocked vs partitioned; profile (e.g. JFR, `pg_stat_statements`) **before** any tuning; chunk-size sweep.
- **Done when:** results table exists with real measured numbers; if 10k clients > 10 s the report states the real figure and bottleneck.
- **Avoid:** tuning DB durability silently; cherry-picking the best run; a generator whose categories the rules were trivially built around (include adversarial noise).

## M13 — Hardening, optional dashboard, documentation
- **Goal:** polish and defence material.
- **Files:** `docs/` (architecture, ER, sequence diagrams exported; algorithm & complexity write-up; test evidence; limitations/future work; defence Q&A), `docs/report-outline.md`, optional single-page dashboard (`static/index.html`), security tests (role access).
- **Done when:** README lets a stranger run everything in ≤10 commands; every claim in the report maps to a test or benchmark file; implemented vs future work clearly separated.

---

## Milestone dependency and effort guide
`M0 → M1 → M2 → M3 → M4`, `M1 → M5 → M6`, `M3+M6 → M7 → M8` (core complete = **MVP**), then `M9 / M10 / M11` independent extras, then `M12 → M13`. Suggested cut order if time runs short: M11 → M10 → M9 (keep M12/M13 always). Rough effort for a solo student: M0–M3 ≈ 1 week, M4–M8 ≈ 4–5 weeks, extras ≈ 2–3 weeks, M12–M13 ≈ 2 weeks.

## Definition of done (project-wide)
Tests green in CI · invariants query clean · decision log and notes updated · you can explain every class you added · no unimplemented feature described as done.
