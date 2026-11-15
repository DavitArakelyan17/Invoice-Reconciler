# Testing and verification — what is proven, and how

## Executed and passing in the development sandbox (no Spring, JDK 21 + PostgreSQL 16)
| area | how |
|---|---|
| Engine (rules, scoring, allocation, client resolution, FX, multi-invoice) | JUnit tests run with a stub runner; engine tests in `ReconciliationEngineTest`, `ClientResolverTest` |
| Money, normalisers, similarity, CSV parser, JSON helper | unit tests |
| All SQL migrations V0–V5 | applied to a real PostgreSQL 16 |
| 26 schema constraint checks (`src/test/resources/schema_constraints_check.sql`) | each constraint attacked with a violating statement |
| Concurrent double-spend protection | real 2-session race on PostgreSQL: conditional UPDATE kept `outstanding >= 0` |
| Quality metrics, ablation, thresholds, seeds | `EvaluationMain` (docs/benchmark-results/evaluation.md) |
| Engine performance | `EngineBenchmarkMain` |

## Written and independently code-reviewed, but NOT compiled or run in the sandbox
The Spring layers (Batch job, JDBC repositories, services, API, integration tests) need Maven Central, which the sandbox cannot reach.
They were reviewed line by line by a second reviewer (13 defects found and fixed, including a compile error, a restart-semantics risk and a benchmark-load constraint violation).
**The first `mvn verify` on your machine may still show compile or test errors. This is expected; paste them and they are fixed quickly.**

## Integration tests (Testcontainers, real PostgreSQL 17)
| test | proves |
|---|---|
| `PostingServiceIT` | 32 concurrent payments on one invoice: exactly 10 post, 22 → review, invoice never overspent, invariants clean; replay of a decision changes nothing |
| `ReconciliationJobIT` | CSV → run → all invoices PAID once; second run posts nothing; second concurrent run → 409 |
| `RestartAfterFaultIT` | crash injected after page 2 commits; resume completes with 60/60 paid, no duplicates |
| `BankImportIT` | bad rows rejected with reasons; same txn id in another file = duplicate; bad header refused; identical file = no-op |
| `ApiSmokeIT` | real HTTP: 401/403, import, run, read decision with evidence |
| `ApplicationContextIT` | context starts, Flyway and Batch tables exist |

## How to run
    docker compose up -d --wait && mvn verify
Reports: `target/surefire-reports` (unit), `target/failsafe-reports` (integration).


## Update 2026-11-13: verified on the author's machine
`mvn verify` (Java 21.0.11, PostgreSQL 17 via Testcontainers) passes: 68 unit tests and 13 integration tests
(posting, bulk poster incl. ledger-order regression, full batch job, restart after injected crash, bank import, API smoke, context).
The earlier statement that the Spring layer was "not compiled or run" is therefore outdated.
End-to-end benchmark (10,295 clients / 31,741 invoices / 20,000 payments, 4 CPUs): about 28.4-29.3 s, invariants clean;
the 10 s target is NOT met on this machine (see docs/benchmark-results/db-benchmark-final-runs.md). The web UI is manually tested only.
