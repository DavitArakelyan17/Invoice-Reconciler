-- M2 / V3: rule configuration versions, runs, decisions, evidence, FX, allocations, ledger, review.

CREATE TABLE rule_config_version (
    id                    BIGSERIAL PRIMARY KEY,
    created_at            TIMESTAMPTZ  NOT NULL DEFAULT now(),
    created_by            VARCHAR(80)  NOT NULL,
    description           VARCHAR(255),
    auto_threshold        INT     NOT NULL,
    review_threshold      INT     NOT NULL,
    margin                INT     NOT NULL,
    candidate_cap         INT     NOT NULL,
    due_grace_days        INT     NOT NULL,
    name_fuzzy_min        NUMERIC(4,3) NOT NULL,
    multi_invoice_enabled BOOLEAN NOT NULL,
    multi_invoice_max     INT     NOT NULL,
    fx_enabled            BOOLEAN NOT NULL,
    fx_tolerance_bps      INT     NOT NULL,
    CONSTRAINT ck_rule_cfg CHECK (auto_threshold BETWEEN 1 AND 100 AND review_threshold BETWEEN 0 AND auto_threshold
                                  AND candidate_cap >= 1 AND margin >= 0)
);
CREATE TABLE rule_weight (
    config_id  BIGINT      NOT NULL REFERENCES rule_config_version (id),
    rule_code  VARCHAR(40) NOT NULL,
    weight     INT         NOT NULL,
    disabled   BOOLEAN     NOT NULL DEFAULT FALSE,
    PRIMARY KEY (config_id, rule_code)
);

CREATE TABLE reconciliation_run (
    id                 BIGSERIAL PRIMARY KEY,
    scope_key          VARCHAR(60) NOT NULL DEFAULT 'GLOBAL',
    rule_config_id     BIGINT      NOT NULL REFERENCES rule_config_version (id),
    status             VARCHAR(12) NOT NULL DEFAULT 'RUNNING',
    requested_by       VARCHAR(80) NOT NULL,
    started_at         TIMESTAMPTZ NOT NULL DEFAULT now(),
    finished_at        TIMESTAMPTZ,
    batch_execution_id BIGINT,
    payments_total     INT NOT NULL DEFAULT 0,
    auto_count         INT NOT NULL DEFAULT 0,
    review_count       INT NOT NULL DEFAULT 0,
    unmatched_count    INT NOT NULL DEFAULT 0,
    invariants_ok      BOOLEAN,
    message            TEXT,
    CONSTRAINT ck_run_status CHECK (status IN ('RUNNING', 'COMPLETED', 'FAILED'))
);
-- at most ONE active run per scope: a second concurrent run cannot even be registered
CREATE UNIQUE INDEX uq_run_one_active_per_scope ON reconciliation_run (scope_key) WHERE status = 'RUNNING';

CREATE TABLE fx_rate (
    id             BIGSERIAL PRIMARY KEY,
    base_currency  CHAR(3)       NOT NULL,
    quote_currency CHAR(3)       NOT NULL,
    rate           NUMERIC(24,12) NOT NULL,           -- units of QUOTE per 1 BASE
    effective_at   TIMESTAMPTZ   NOT NULL,
    source         VARCHAR(60)   NOT NULL,
    retrieved_at   TIMESTAMPTZ   NOT NULL DEFAULT now(),
    CONSTRAINT uq_fx_rate UNIQUE (base_currency, quote_currency, effective_at, source),
    CONSTRAINT ck_fx_rate CHECK (rate > 0 AND base_currency <> quote_currency)
);
CREATE INDEX ix_fx_rate_lookup ON fx_rate (base_currency, quote_currency, effective_at DESC);

CREATE TABLE match_decision (
    id                     BIGSERIAL PRIMARY KEY,
    run_id                 BIGINT REFERENCES reconciliation_run (id),   -- NULL for manual (review) decisions
    payment_id             BIGINT       NOT NULL REFERENCES bank_transaction (id),
    outcome                VARCHAR(16)  NOT NULL,
    score                  INT          NOT NULL,
    band                   VARCHAR(8)   NOT NULL,
    primary_invoice_id     BIGINT REFERENCES invoice (id),
    reason_codes           TEXT[]       NOT NULL,
    credit_remaining_minor BIGINT       NOT NULL,
    runner_up_score        INT          NOT NULL DEFAULT 0,
    decided_by             VARCHAR(80)  NOT NULL,
    created_at             TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT uq_decision_run_payment UNIQUE (run_id, payment_id),   -- one decision per payment per run (idempotency)
    CONSTRAINT ck_decision_outcome CHECK (outcome IN ('AUTO_MATCH', 'PARTIAL_MATCH', 'OVERPAYMENT', 'REVIEW_REQUIRED', 'UNMATCHED')),
    CONSTRAINT ck_decision_band CHECK (band IN ('HIGH', 'MEDIUM', 'LOW')),
    CONSTRAINT ck_decision_score CHECK (score BETWEEN 0 AND 100)
);
CREATE INDEX ix_decision_payment ON match_decision (payment_id);
CREATE INDEX ix_decision_run_outcome ON match_decision (run_id, outcome);

CREATE TABLE match_evidence (
    id          BIGSERIAL PRIMARY KEY,
    decision_id BIGINT      NOT NULL REFERENCES match_decision (id),
    invoice_id  BIGINT REFERENCES invoice (id),
    rule_code   VARCHAR(40) NOT NULL,
    points      INT         NOT NULL,
    detail      JSONB       NOT NULL DEFAULT '{}'
);
CREATE INDEX ix_evidence_decision ON match_evidence (decision_id);

CREATE TABLE allocation (
    id                   BIGSERIAL PRIMARY KEY,
    decision_id          BIGINT       NOT NULL REFERENCES match_decision (id),
    payment_id           BIGINT       NOT NULL,
    invoice_id           BIGINT       NOT NULL,
    payment_currency     CHAR(3)      NOT NULL,
    invoice_currency     CHAR(3)      NOT NULL,
    payment_amount_minor BIGINT       NOT NULL,
    invoice_amount_minor BIGINT       NOT NULL,
    fx_rate_id           BIGINT REFERENCES fx_rate (id),
    idempotency_key      VARCHAR(120) NOT NULL,
    created_at           TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT uq_allocation_key UNIQUE (idempotency_key),
    -- the currency stored on the allocation MUST be the currency of the payment / invoice it points to
    CONSTRAINT fk_allocation_payment FOREIGN KEY (payment_id, payment_currency) REFERENCES bank_transaction (id, currency),
    CONSTRAINT fk_allocation_invoice FOREIGN KEY (invoice_id, invoice_currency) REFERENCES invoice (id, currency),
    CONSTRAINT ck_allocation_positive CHECK (payment_amount_minor > 0 AND invoice_amount_minor > 0),
    -- same currency: identical amounts and no rate; different currency: a stored, auditable rate is mandatory
    CONSTRAINT ck_allocation_fx CHECK (
        (payment_currency = invoice_currency AND payment_amount_minor = invoice_amount_minor AND fx_rate_id IS NULL)
        OR (payment_currency <> invoice_currency AND fx_rate_id IS NOT NULL))
);
CREATE INDEX ix_allocation_payment ON allocation (payment_id);
CREATE INDEX ix_allocation_invoice ON allocation (invoice_id);

CREATE TABLE ledger_entry (
    id                      BIGSERIAL PRIMARY KEY,
    allocation_id           BIGINT      NOT NULL REFERENCES allocation (id),
    client_id               BIGINT      NOT NULL REFERENCES client (id),
    invoice_id              BIGINT      NOT NULL REFERENCES invoice (id),
    entry_type              VARCHAR(16) NOT NULL,
    amount_minor            BIGINT      NOT NULL,
    currency                CHAR(3)     NOT NULL,
    outstanding_after_minor BIGINT      NOT NULL,
    created_at              TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT uq_ledger_allocation UNIQUE (allocation_id),            -- exactly one ledger entry per allocation
    CONSTRAINT ck_ledger_type CHECK (entry_type IN ('PAYMENT_APPLIED', 'REVERSAL')),
    CONSTRAINT ck_ledger_amount CHECK (amount_minor > 0 AND outstanding_after_minor >= 0)
);
CREATE INDEX ix_ledger_invoice ON ledger_entry (invoice_id, id);
CREATE INDEX ix_ledger_client ON ledger_entry (client_id, id);

CREATE TABLE review_case (
    id          BIGSERIAL PRIMARY KEY,
    decision_id BIGINT      NOT NULL REFERENCES match_decision (id),
    payment_id  BIGINT      NOT NULL REFERENCES bank_transaction (id),
    status      VARCHAR(10) NOT NULL DEFAULT 'OPEN',
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    resolved_at TIMESTAMPTZ,
    CONSTRAINT uq_review_case_decision UNIQUE (decision_id),
    CONSTRAINT ck_review_status CHECK (status IN ('OPEN', 'RESOLVED')),
    CONSTRAINT ck_review_resolved CHECK ((status = 'RESOLVED') = (resolved_at IS NOT NULL))
);
-- a payment can have at most one OPEN case at a time
CREATE UNIQUE INDEX uq_review_one_open_per_payment ON review_case (payment_id) WHERE status = 'OPEN';

CREATE TABLE review_resolution (
    id                   BIGSERIAL PRIMARY KEY,
    case_id              BIGINT       NOT NULL REFERENCES review_case (id),
    action               VARCHAR(20)  NOT NULL,
    resolved_by          VARCHAR(80)  NOT NULL,
    note                 VARCHAR(500),
    resolution_decision_id BIGINT REFERENCES match_decision (id),
    resolved_at          TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT uq_resolution_case UNIQUE (case_id),
    CONSTRAINT ck_resolution_action CHECK (action IN ('APPROVE_CANDIDATE', 'REJECT', 'MANUAL_ALLOCATE'))
);
