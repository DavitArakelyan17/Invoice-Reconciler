-- M2 / V1: clients and invoices. Money = BIGINT minor units + ISO currency code. Integrity rules live in the database.

CREATE TABLE client (
    id          BIGSERIAL PRIMARY KEY,
    code        VARCHAR(40)  NOT NULL UNIQUE,
    legal_name  VARCHAR(255) NOT NULL,
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT now()
);

CREATE TABLE client_alias (
    id         BIGSERIAL PRIMARY KEY,
    client_id  BIGINT       NOT NULL REFERENCES client (id),
    alias      VARCHAR(255) NOT NULL,
    CONSTRAINT uq_client_alias UNIQUE (client_id, alias)
);

CREATE TABLE client_bank_account (
    id         BIGSERIAL PRIMARY KEY,
    client_id  BIGINT      NOT NULL REFERENCES client (id),
    account    VARCHAR(64) NOT NULL,
    CONSTRAINT uq_client_bank_account UNIQUE (account)
);
CREATE INDEX ix_client_bank_account_client ON client_bank_account (client_id);

CREATE TABLE invoice (
    id                 BIGSERIAL PRIMARY KEY,
    client_id          BIGINT      NOT NULL REFERENCES client (id),
    invoice_no         VARCHAR(64) NOT NULL,
    issue_date         DATE        NOT NULL,
    due_date           DATE        NOT NULL,
    currency           CHAR(3)     NOT NULL,
    original_minor     BIGINT      NOT NULL,
    outstanding_minor  BIGINT      NOT NULL,
    status             VARCHAR(16) NOT NULL DEFAULT 'OPEN',
    version            BIGINT      NOT NULL DEFAULT 0,
    created_at         TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT uq_invoice_client_no UNIQUE (client_id, invoice_no),
    CONSTRAINT uq_invoice_id_currency UNIQUE (id, currency),   -- target of the composite FK from allocation
    CONSTRAINT ck_invoice_currency CHECK (currency ~ '^[A-Z]{3}$'),
    CONSTRAINT ck_invoice_status CHECK (status IN ('OPEN', 'PARTIALLY_PAID', 'PAID', 'CANCELLED')),
    CONSTRAINT ck_invoice_dates CHECK (due_date >= issue_date),
    CONSTRAINT ck_invoice_amounts CHECK (original_minor > 0 AND outstanding_minor >= 0 AND outstanding_minor <= original_minor),
    -- status must agree with the amounts, so a bug cannot leave a "PAID" invoice with money outstanding
    CONSTRAINT ck_invoice_status_amounts CHECK (
        status = 'CANCELLED'
        OR (status = 'OPEN'           AND outstanding_minor = original_minor)
        OR (status = 'PARTIALLY_PAID' AND outstanding_minor > 0 AND outstanding_minor < original_minor)
        OR (status = 'PAID'           AND outstanding_minor = 0))
);
CREATE INDEX ix_invoice_client_open ON invoice (client_id, currency) WHERE status IN ('OPEN', 'PARTIALLY_PAID');
