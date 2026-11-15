# Architecture

## Style: modular monolith, pure core
One deployable. Packages are the modules; dependencies point inward toward a **pure engine** that has no database, clock, random or Spring.

    api            REST controllers, API-key filter, error mapping, read models (QueryRepository)
    batch          Spring Batch job (2 steps), RunService (lifecycle), fault injection for restart tests
    imports        bank CSV parsing + idempotent import
    repo           JDBC repositories, master data, rule-config versions, FX rates
    ledger         PostingService (ONLY place financial state changes), AuditService, InvariantChecker
    review         human resolution of review cases
    engine         PURE: normalisation, similarity, candidate generation, rules, scoring, allocation, client resolution
    bench          synthetic data, labelled evaluation, benchmarks
    common         Money, currency units, small JSON helper

Why: the engine can be tested exhaustively and fast with no infrastructure (and is the part a committee will probe); every write goes
through one class, so the money invariants have one place to hold.

## Data model (ER)
```mermaid
erDiagram
  client ||--o{ client_alias : has
  client ||--o{ client_bank_account : has
  client ||--o{ invoice : owes
  bank_import_batch ||--o{ bank_transaction : contains
  client |o--o{ bank_transaction : "resolved to"
  reconciliation_run ||--o{ match_decision : produces
  bank_transaction ||--o{ match_decision : "decided by"
  match_decision ||--o{ match_evidence : explained_by
  match_decision ||--o{ allocation : posts
  invoice ||--o{ allocation : receives
  allocation ||--|| ledger_entry : records
  match_decision ||--o| review_case : opens
  review_case ||--o| review_resolution : closed_by
  rule_config_version ||--o{ reconciliation_run : configures
  fx_rate ||--o{ allocation : converts
```
Key constraints (all verified by SQL checks, see TESTING_AND_VERIFICATION.md):
- amounts BIGINT minor units + `CHAR(3)` currency; composite foreign keys force payment currency = allocation currency and invoice currency = allocation currency;
- invoice `status` must agree with its amounts (`PAID` ⇔ outstanding = 0);
- `UNIQUE` file hash, `(statement_account, bank_txn_id)`, `(run, payment)`, allocation idempotency key, one ledger entry per allocation;
- partial unique index: **one RUNNING run per scope**;
- append-only triggers on allocation, ledger, audit, decision, evidence, config, resolution (corrections are new rows, never edits).

## One reconciliation run
```mermaid
sequenceDiagram
  participant API
  participant RS as RunService
  participant B as Spring Batch
  participant E as Engine (pure)
  participant P as PostingService
  participant DB as PostgreSQL
  API->>RS: POST /runs
  RS->>DB: INSERT run (unique RUNNING per scope)
  RS->>B: start job (runId parameter)
  B->>DB: Step 1 resolve clients (chunks of 500)
  loop pages of 200 clients (own transaction, retry x3)
    B->>DB: bulk-load work units (open invoices + payments)
    B->>E: decide(unit, config, fx)  [pure]
    B->>P: post(decision)
    P->>DB: INSERT decision+evidence; conditional UPDATE invoice; INSERT allocation+ledger (savepoint)
  end
  RS->>DB: invariant queries, counts, status
```
**Restart:** same `runId` = same Batch job instance. Pages already committed are skipped by idempotency keys; a crash *after* commit
and *before* Batch bookkeeping (the worst moment) is reproduced by `RestartAfterFaultIT`.

**Concurrency:** `UPDATE invoice SET outstanding_minor = outstanding_minor - ? WHERE id = ? AND outstanding_minor >= ?`; zero rows updated ⇒
`AllocationConflictException` ⇒ the decision is downgraded to `REVIEW_REQUIRED / ALLOCATION_CONFLICT` inside a savepoint, so one conflict does not roll back the page.

## Decisions worth defending (full log in PROJECT_NOTES.md)
| decision | alternative | reason |
|---|---|---|
| plain JDBC | JPA | bulk set-based SQL, explicit constraints/locking, no lazy-loading surprises; fewer moving parts to explain |
| minor units BIGINT + currency | NUMERIC | exact, fast, impossible to store 10.005 EUR |
| per-client work unit | global matching | payments only compete for their client's invoices: removes O(P×I); natural unit of parallelism |
| scored rules + hard safety conditions | ML model | explainable, auditable, no training data needed; ML is future work |
| API-key filter with 3 roles | Spring Security/OAuth | proportionate to scope; segregation of duties still shown; stated as a limitation |
| hand-written JSON helper, API docs | Jackson trees, springdoc | avoids Jackson 2/3 differences with Boot 4; docs under our control |
| parallel decision computation | Batch partitioning | decisions are CPU-bound and pure; DB posting stays serial per page (see limitations) |
