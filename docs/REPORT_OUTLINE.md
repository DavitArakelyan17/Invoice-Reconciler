# Written report outline (target 50–70 pages)

1. **Introduction** (3 p.) problem, who suffers, goals, scope, contribution.
2. **Background and related work** (6 p.) bank reconciliation, record linkage, string similarity (Levenshtein, Jaro-Winkler), subset-sum, idempotent processing, batch processing.
3. **Requirements** (4 p.) functional/non-functional, acceptance criteria (PROJECT_NOTES §2, §7).
4. **Design** (10 p.) architecture, ER diagram, state machines (invoice, payment, run, review), money handling, security, decision log.
5. **Matching engine** (10 p.) pipeline, rules and weights, safety conditions, multi-invoice, FX, complexity (docs/ALGORITHM.md).
6. **Persistence and correctness** (6 p.) constraints, concurrency control, idempotency, restart (docs/ARCHITECTURE.md).
7. **Implementation** (5 p.) Spring Batch job, API, observability.
8. **Evaluation** (10 p.) data generator, metrics, results, ablation, sweep, performance, threats to validity (docs/EVALUATION.md).
9. **Testing** (4 p.) test pyramid, integration tests, fault injection (docs/TESTING_AND_VERIFICATION.md).
10. **Discussion and limitations** (3 p.), **Conclusion and future work** (2 p.).
Appendices: API reference, SQL schema, reproduction commands, benchmark raw reports.
