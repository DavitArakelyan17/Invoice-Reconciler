# Automated B2B Invoice Reconciler

Matches incoming bank payments to open B2B invoices, **explains every decision**, posts allocations **exactly once**, and routes
uncertain cases to a human. Java · Spring Boot · Spring Batch · PostgreSQL (plain JDBC, Flyway migrations).

Money is `BigDecimal` / BIGINT minor units with an explicit ISO currency; the system never matches across currencies silently.

## Run (about 6 commands)

    docker compose up -d --wait         # PostgreSQL 17
    mvn verify                          # unit tests + Testcontainers integration tests (needs Docker)
    mvn spring-boot:run                 # API on http://localhost:8080 (keys: see application.yml)
    scripts/run-engine-evaluation.sh    # quality metrics + engine benchmark -> docs/benchmark-results/
    scripts/run-db-benchmark.sh 10000   # end-to-end Spring Batch + PostgreSQL benchmark (recreates the DB!)

## Try it (curl)

    K="X-API-Key: dev-operator-key"
    curl -X POST localhost:8080/api/v1/clients -H "$K" -H 'Content-Type: application/json' \
      -d '{"code":"ACME","legalName":"Acme GmbH","bankAccounts":["DE89370400440532013000"]}'
    curl -X POST localhost:8080/api/v1/invoices -H "$K" -H 'Content-Type: application/json' \
      -d '{"clientCode":"ACME","invoiceNo":"INV-2026-0042","issueDate":"2026-10-01","dueDate":"2026-10-31","amount":"1200.00","currency":"EUR"}'
    curl -X POST "localhost:8080/api/v1/bank-imports?fileName=oct.csv" -H "$K" -H 'Content-Type: text/csv' --data-binary @oct.csv
    curl -X POST localhost:8080/api/v1/runs -H "$K" -H 'Content-Type: application/json' -d '{}'
    curl localhost:8080/api/v1/decisions/1 -H "X-API-Key: dev-auditor-key"     # score, rules fired, allocations

Bank CSV header: `statement_account,bank_txn_id,booking_date,value_date,amount,currency,payer_account,payer_name,reference`

## Documents

| file | content |
|---|---|
| docs/ARCHITECTURE.md | modules, ER diagram, run sequence, design decisions |
| docs/ALGORITHM.md | matching rules, scoring, safety conditions, complexity |
| docs/EVALUATION.md | how quality is measured, results, honest limits |
| docs/benchmark-results/ | generated reports (evaluation, engine benchmark, DB benchmark when run) |
| docs/api.md | REST API reference |
| docs/TESTING_AND_VERIFICATION.md | what was verified and how; what you must run yourself |
| docs/DEFENCE_QA.md | questions a committee will ask, with answers |
| docs/REPORT_OUTLINE.md | chapter-by-chapter outline of the written thesis |
| PROJECT_NOTES.md | analysis, decision log, milestone log |

## Web UI and demo (for the presentation)

```bash
docker compose up -d --wait
mvn spring-boot:run -Dspring-boot.run.profiles=demo      # or: scripts/run-demo.sh
```

Open <http://localhost:8080>. Sign in with a development key:
`dev-operator-key` (imports, starts runs), `dev-reviewer-key` (resolves review cases), `dev-auditor-key` (read-only).
The demo profile loads about 60 synthetic clients on first start only (`-Ddemo.clients=N` to change).

Suggested demo flow: Overview -> Start reconciliation run -> open a run's decisions -> click a decision to show the
evidence (points per rule) -> Review queue (sign in as reviewer) -> approve one case -> Audit trail -> Clients -> invoice ledger.
The UI is one static file (`src/main/resources/static/index.html`, no external dependencies).
