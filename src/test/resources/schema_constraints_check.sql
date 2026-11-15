-- Runs against a migrated database inside a transaction that is rolled back. Every check must raise a constraint error.
-- Output: one line per check, "PASS" or "FAIL". Usable by hand: psql -f schema_constraints_check.sql
BEGIN;
CREATE FUNCTION pg_temp.expect_violation(label text, stmt text) RETURNS void AS $$
BEGIN
    BEGIN
        EXECUTE stmt;
        RAISE NOTICE 'FAIL  % (statement was accepted)', label;
    EXCEPTION WHEN integrity_constraint_violation OR check_violation OR unique_violation OR foreign_key_violation THEN
        RAISE NOTICE 'PASS  %', label;
    END;
END; $$ LANGUAGE plpgsql;

INSERT INTO client (id, code, legal_name) VALUES (9001, 'T1', 'Test One');
INSERT INTO invoice (id, client_id, invoice_no, issue_date, due_date, currency, original_minor, outstanding_minor, status)
VALUES (9001, 9001, 'INV-1', '2026-01-01', '2026-02-01', 'EUR', 10000, 10000, 'OPEN');
INSERT INTO bank_import_batch (id, source_file_name, file_sha256) VALUES (9001, 'f.csv', repeat('a', 64));
INSERT INTO bank_transaction (id, batch_id, statement_account, bank_txn_id, booking_date, value_date, currency, amount_minor, unallocated_minor, content_hash)
VALUES (9001, 9001, 'ACC', 'T-1', '2026-02-01', '2026-02-01', 'EUR', 10000, 10000, repeat('b', 64));
INSERT INTO rule_config_version (id, created_by, auto_threshold, review_threshold, margin, candidate_cap, due_grace_days, name_fuzzy_min,
        multi_invoice_enabled, multi_invoice_max, fx_enabled, fx_tolerance_bps) VALUES (9001, 't', 75, 50, 15, 20, 30, 0.92, true, 6, false, 100);
INSERT INTO reconciliation_run (id, rule_config_id, requested_by) VALUES (9001, 9001, 't');
INSERT INTO match_decision (id, run_id, payment_id, outcome, score, band, reason_codes, credit_remaining_minor, decided_by)
VALUES (9001, 9001, 9001, 'AUTO_MATCH', 90, 'HIGH', ARRAY['X'], 0, 'ENGINE');
INSERT INTO allocation (id, decision_id, payment_id, invoice_id, payment_currency, invoice_currency, payment_amount_minor, invoice_amount_minor, idempotency_key)
VALUES (9001, 9001, 9001, 9001, 'EUR', 'EUR', 100, 100, 'k1');
INSERT INTO ledger_entry (id, allocation_id, client_id, invoice_id, entry_type, amount_minor, currency, outstanding_after_minor)
VALUES (9001, 9001, 9001, 9001, 'PAYMENT_APPLIED', 100, 'EUR', 9900);
INSERT INTO audit_event (id, actor, event_type, entity_type) VALUES (9001, 't', 'X', 'Y');
INSERT INTO review_case (id, decision_id, payment_id) VALUES (9001, 9001, 9001);
INSERT INTO match_decision (id, run_id, payment_id, outcome, score, band, reason_codes, credit_remaining_minor, decided_by)
VALUES (9002, NULL, 9001, 'REVIEW_REQUIRED', 60, 'MEDIUM', ARRAY['X'], 0, 'ENGINE');
INSERT INTO bank_transaction (id, batch_id, statement_account, bank_txn_id, booking_date, value_date, currency, amount_minor, unallocated_minor, content_hash)
VALUES (9002, 9001, 'ACC', 'T-USD', '2026-02-01', '2026-02-01', 'USD', 10000, 10000, repeat('f', 64));

SELECT pg_temp.expect_violation('invoice outstanding > original',
  $q$INSERT INTO invoice (client_id,invoice_no,issue_date,due_date,currency,original_minor,outstanding_minor,status) VALUES (9001,'X1','2026-01-01','2026-02-01','EUR',100,200,'OPEN')$q$);
SELECT pg_temp.expect_violation('invoice negative original',
  $q$INSERT INTO invoice (client_id,invoice_no,issue_date,due_date,currency,original_minor,outstanding_minor,status) VALUES (9001,'X2','2026-01-01','2026-02-01','EUR',-5,0,'PAID')$q$);
SELECT pg_temp.expect_violation('invoice PAID with money outstanding',
  $q$INSERT INTO invoice (client_id,invoice_no,issue_date,due_date,currency,original_minor,outstanding_minor,status) VALUES (9001,'X3','2026-01-01','2026-02-01','EUR',100,50,'PAID')$q$);
SELECT pg_temp.expect_violation('invoice OPEN but partly paid',
  $q$INSERT INTO invoice (client_id,invoice_no,issue_date,due_date,currency,original_minor,outstanding_minor,status) VALUES (9001,'X4','2026-01-01','2026-02-01','EUR',100,50,'OPEN')$q$);
SELECT pg_temp.expect_violation('invoice bad currency code',
  $q$INSERT INTO invoice (client_id,invoice_no,issue_date,due_date,currency,original_minor,outstanding_minor,status) VALUES (9001,'X5','2026-01-01','2026-02-01','eur',100,100,'OPEN')$q$);
SELECT pg_temp.expect_violation('duplicate invoice number per client',
  $q$INSERT INTO invoice (client_id,invoice_no,issue_date,due_date,currency,original_minor,outstanding_minor,status) VALUES (9001,'INV-1','2026-01-01','2026-02-01','EUR',100,100,'OPEN')$q$);
SELECT pg_temp.expect_violation('same import file twice',
  $q$INSERT INTO bank_import_batch (source_file_name,file_sha256) VALUES ('again.csv', repeat('a',64))$q$);
SELECT pg_temp.expect_violation('duplicate bank transaction id',
  $q$INSERT INTO bank_transaction (batch_id,statement_account,bank_txn_id,booking_date,value_date,currency,amount_minor,unallocated_minor,content_hash) VALUES (9001,'ACC','T-1','2026-02-01','2026-02-01','EUR',5,5,repeat('c',64))$q$);
SELECT pg_temp.expect_violation('unallocated greater than amount',
  $q$INSERT INTO bank_transaction (batch_id,statement_account,bank_txn_id,booking_date,value_date,currency,amount_minor,unallocated_minor,content_hash) VALUES (9001,'ACC','T-2','2026-02-01','2026-02-01','EUR',5,6,repeat('d',64))$q$);
SELECT pg_temp.expect_violation('MATCHED payment with money left',
  $q$INSERT INTO bank_transaction (batch_id,statement_account,bank_txn_id,booking_date,value_date,currency,amount_minor,unallocated_minor,content_hash,status) VALUES (9001,'ACC','T-3','2026-02-01','2026-02-01','EUR',5,2,repeat('e',64),'MATCHED')$q$);
SELECT pg_temp.expect_violation('second RUNNING run in the same scope',
  $q$INSERT INTO reconciliation_run (rule_config_id, requested_by) VALUES (9001,'t')$q$);
SELECT pg_temp.expect_violation('second decision for same payment in same run',
  $q$INSERT INTO match_decision (run_id,payment_id,outcome,score,band,reason_codes,credit_remaining_minor,decided_by) VALUES (9001,9001,'UNMATCHED',0,'LOW',ARRAY['X'],0,'ENGINE')$q$);
SELECT pg_temp.expect_violation('decision score out of range',
  $q$INSERT INTO match_decision (run_id,payment_id,outcome,score,band,reason_codes,credit_remaining_minor,decided_by) VALUES (NULL,9001,'UNMATCHED',101,'LOW',ARRAY['X'],0,'u')$q$);
SELECT pg_temp.expect_violation('allocation idempotency key reused',
  $q$INSERT INTO allocation (decision_id,payment_id,invoice_id,payment_currency,invoice_currency,payment_amount_minor,invoice_amount_minor,idempotency_key) VALUES (9001,9001,9001,'EUR','EUR',1,1,'k1')$q$);
SELECT pg_temp.expect_violation('allocation currency differs from invoice currency (composite FK)',
  $q$INSERT INTO allocation (decision_id,payment_id,invoice_id,payment_currency,invoice_currency,payment_amount_minor,invoice_amount_minor,idempotency_key) VALUES (9001,9001,9001,'EUR','USD',1,1,'k2')$q$);
SELECT pg_temp.expect_violation('allocation currency differs from payment currency (composite FK)',
  $q$INSERT INTO allocation (decision_id,payment_id,invoice_id,payment_currency,invoice_currency,payment_amount_minor,invoice_amount_minor,idempotency_key) VALUES (9001,9001,9001,'USD','EUR',1,1,'k3')$q$);
SELECT pg_temp.expect_violation('same-currency allocation with different amounts',
  $q$INSERT INTO allocation (decision_id,payment_id,invoice_id,payment_currency,invoice_currency,payment_amount_minor,invoice_amount_minor,idempotency_key) VALUES (9001,9001,9001,'EUR','EUR',1,2,'k4')$q$);
SELECT pg_temp.expect_violation('zero-amount allocation',
  $q$INSERT INTO allocation (decision_id,payment_id,invoice_id,payment_currency,invoice_currency,payment_amount_minor,invoice_amount_minor,idempotency_key) VALUES (9001,9001,9001,'EUR','EUR',0,0,'k5')$q$);
SELECT pg_temp.expect_violation('second ledger entry for one allocation',
  $q$INSERT INTO ledger_entry (allocation_id,client_id,invoice_id,entry_type,amount_minor,currency,outstanding_after_minor) VALUES (9001,9001,9001,'PAYMENT_APPLIED',1,'EUR',1)$q$);
SELECT pg_temp.expect_violation('UPDATE on ledger_entry', $q$UPDATE ledger_entry SET amount_minor = 5 WHERE id = 9001$q$);
SELECT pg_temp.expect_violation('DELETE on ledger_entry', $q$DELETE FROM ledger_entry WHERE id = 9001$q$);
SELECT pg_temp.expect_violation('UPDATE on allocation', $q$UPDATE allocation SET invoice_amount_minor = 5, payment_amount_minor = 5 WHERE id = 9001$q$);
SELECT pg_temp.expect_violation('DELETE on audit_event', $q$DELETE FROM audit_event WHERE id = 9001$q$);
SELECT pg_temp.expect_violation('UPDATE on match_decision', $q$UPDATE match_decision SET outcome = 'UNMATCHED' WHERE id = 9001$q$);
SELECT pg_temp.expect_violation('second OPEN review case for the same payment',
  $q$INSERT INTO review_case (decision_id,payment_id) VALUES (9002, 9001)$q$);
SELECT pg_temp.expect_violation('cross-currency allocation without a stored FX rate',
  $q$INSERT INTO allocation (decision_id,payment_id,invoice_id,payment_currency,invoice_currency,payment_amount_minor,invoice_amount_minor,idempotency_key) VALUES (9001,9002,9001,'USD','EUR',100,92,'k7')$q$);
ROLLBACK;
