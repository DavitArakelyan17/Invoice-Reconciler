-- M2 / V4: audit trail and append-only enforcement.

CREATE TABLE audit_event (
    id          BIGSERIAL PRIMARY KEY,
    ts          TIMESTAMPTZ NOT NULL DEFAULT now(),
    actor       VARCHAR(80) NOT NULL,
    event_type  VARCHAR(40) NOT NULL,
    entity_type VARCHAR(40) NOT NULL,
    entity_id   BIGINT,
    run_id      BIGINT REFERENCES reconciliation_run (id),
    payload     JSONB NOT NULL DEFAULT '{}'
);
CREATE INDEX ix_audit_entity ON audit_event (entity_type, entity_id);
CREATE INDEX ix_audit_run ON audit_event (run_id);

-- Financial history is append-only: corrections are new rows (e.g. REVERSAL), never edits.
CREATE FUNCTION forbid_modification() RETURNS trigger AS $$
BEGIN
    RAISE EXCEPTION '% on % is not allowed: table is append-only', TG_OP, TG_TABLE_NAME
        USING ERRCODE = 'integrity_constraint_violation';
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER trg_allocation_immutable     BEFORE UPDATE OR DELETE ON allocation          FOR EACH ROW EXECUTE FUNCTION forbid_modification();
CREATE TRIGGER trg_ledger_immutable         BEFORE UPDATE OR DELETE ON ledger_entry        FOR EACH ROW EXECUTE FUNCTION forbid_modification();
CREATE TRIGGER trg_audit_immutable          BEFORE UPDATE OR DELETE ON audit_event         FOR EACH ROW EXECUTE FUNCTION forbid_modification();
CREATE TRIGGER trg_decision_immutable       BEFORE UPDATE OR DELETE ON match_decision      FOR EACH ROW EXECUTE FUNCTION forbid_modification();
CREATE TRIGGER trg_evidence_immutable       BEFORE UPDATE OR DELETE ON match_evidence      FOR EACH ROW EXECUTE FUNCTION forbid_modification();
CREATE TRIGGER trg_rule_config_immutable    BEFORE UPDATE OR DELETE ON rule_config_version FOR EACH ROW EXECUTE FUNCTION forbid_modification();
CREATE TRIGGER trg_rule_weight_immutable    BEFORE UPDATE OR DELETE ON rule_weight         FOR EACH ROW EXECUTE FUNCTION forbid_modification();
CREATE TRIGGER trg_resolution_immutable     BEFORE UPDATE OR DELETE ON review_resolution   FOR EACH ROW EXECUTE FUNCTION forbid_modification();
