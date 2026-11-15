# REST API v1

Auth: header `X-API-Key`. Roles — `OPERATOR` (imports, master data, runs, rule configs), `REVIEWER` (resolve review cases), `AUDITOR` (read-only). All roles can read. Wrong key → 401, wrong role → 403. Errors are RFC 7807 problem JSON (400 invalid input, 404, 409 conflict/state, 422 database rule).
Amounts are decimal strings next to `*_minor` integers. Dates ISO-8601.

| method & path | role | purpose |
|---|---|---|
| POST /clients | OPERATOR | `{code, legalName, aliases[], bankAccounts[]}` → 201 `{id}` |
| GET /clients?limit | any | list |
| POST /invoices | OPERATOR | `{clientCode, invoiceNo, issueDate, dueDate, amount, currency}` → 201 |
| POST /invoices/import | OPERATOR | CSV body `client_code,invoice_no,issue_date,due_date,amount,currency`; per-row rejects reported |
| GET /invoices?clientId&status&limit | any | list |
| GET /invoices/{id}/ledger | any | ledger entries of an invoice |
| POST /bank-imports?fileName= | OPERATOR | CSV body; 201 new, **200 if identical bytes were imported before** |
| GET /bank-imports/{id}, /rejects | any | summary; rejected/duplicate lines with reasons |
| POST /runs | OPERATOR | `{ruleConfigId?}` → 202; **409** if a run is active |
| POST /runs/{id}/resume | OPERATOR | restart a FAILED run |
| GET /runs/{id} | any | status, counts, duration, invariants_ok, outcomes |
| GET /decisions?runId&outcome&limit | any | decisions |
| GET /decisions/{id} | any | decision + **evidence** (every rule, points, detail) + allocations |
| GET /review-cases?status&limit | any | queue |
| POST /review-cases/{id}/resolution | REVIEWER | `{action: APPROVE_CANDIDATE\|REJECT\|MANUAL_ALLOCATE, invoiceId?, allocations?[{invoiceId, amount}], note}` |
| GET /clients/{id}/balance | any | outstanding and credit per currency, open invoices |
| GET /audit-events?entityType&entityId&runId&limit | any | append-only audit trail |
| GET/POST /rule-configs | any / OPERATOR | versioned, immutable configs; each run records the config it used |
| GET /actuator/health, /actuator/metrics | open | health, metrics (`recon.decisions`, `recon.run.duration`, `recon.allocation.conflicts`) |
