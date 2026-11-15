-- M2 / V2: bank import batches, staging rows, validated bank transactions.

CREATE TABLE bank_import_batch (
    id               BIGSERIAL PRIMARY KEY,
    source_file_name VARCHAR(255) NOT NULL,
    file_sha256      CHAR(64)     NOT NULL,
    imported_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
    total_rows       INT          NOT NULL DEFAULT 0,
    accepted_rows    INT          NOT NULL DEFAULT 0,
    rejected_rows    INT          NOT NULL DEFAULT 0,
    duplicate_rows   INT          NOT NULL DEFAULT 0,
    -- the same file can never be imported twice (acceptance criterion AC-1)
    CONSTRAINT uq_bank_import_batch_file UNIQUE (file_sha256)
);

CREATE TABLE bank_transaction_staging (
    id            BIGSERIAL PRIMARY KEY,
    batch_id      BIGINT      NOT NULL REFERENCES bank_import_batch (id),
    line_no       INT         NOT NULL,
    raw_line      TEXT        NOT NULL,
    parse_status  VARCHAR(12) NOT NULL,
    reject_reason TEXT,
    CONSTRAINT uq_staging_line UNIQUE (batch_id, line_no),
    CONSTRAINT ck_staging_status CHECK (parse_status IN ('ACCEPTED', 'REJECTED', 'DUPLICATE'))
);

CREATE TABLE bank_transaction (
    id                 BIGSERIAL PRIMARY KEY,
    batch_id           BIGINT       NOT NULL REFERENCES bank_import_batch (id),
    statement_account  VARCHAR(64)  NOT NULL,      -- OUR account the statement belongs to
    bank_txn_id        VARCHAR(64)  NOT NULL,
    payer_account      VARCHAR(64),
    payer_name         VARCHAR(255),
    reference_text     VARCHAR(512),
    booking_date       DATE         NOT NULL,
    value_date         DATE         NOT NULL,
    currency           CHAR(3)      NOT NULL,
    amount_minor       BIGINT       NOT NULL,
    unallocated_minor  BIGINT       NOT NULL,
    content_hash       CHAR(64)     NOT NULL,
    client_id          BIGINT REFERENCES client (id),
    client_resolution  VARCHAR(20),
    status             VARCHAR(20)  NOT NULL DEFAULT 'UNRECONCILED',
    version            BIGINT       NOT NULL DEFAULT 0,
    created_at         TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT uq_bank_txn UNIQUE (statement_account, bank_txn_id),
    CONSTRAINT uq_bank_txn_id_currency UNIQUE (id, currency),
    CONSTRAINT ck_bank_txn_currency CHECK (currency ~ '^[A-Z]{3}$'),
    CONSTRAINT ck_bank_txn_amount CHECK (amount_minor <> 0),
    CONSTRAINT ck_bank_txn_unallocated CHECK (unallocated_minor >= 0 AND unallocated_minor <= GREATEST(amount_minor, 0)),
    CONSTRAINT ck_bank_txn_status CHECK (status IN ('UNRECONCILED', 'UNMATCHED', 'REVIEW', 'PARTIALLY_ALLOCATED', 'MATCHED')),
    CONSTRAINT ck_bank_txn_matched CHECK (status <> 'MATCHED' OR unallocated_minor = 0)
);
CREATE INDEX ix_bank_txn_hash ON bank_transaction (content_hash);
CREATE INDEX ix_bank_txn_eligible ON bank_transaction (client_id) WHERE status IN ('UNRECONCILED', 'UNMATCHED');
CREATE INDEX ix_bank_txn_unresolved ON bank_transaction (id) WHERE client_id IS NULL AND status IN ('UNRECONCILED', 'UNMATCHED');
