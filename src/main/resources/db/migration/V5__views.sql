-- M2 / V5: read models.

-- Per client and currency: what is still owed and what credit (unallocated payment money) the client holds.
CREATE VIEW v_client_balance AS
SELECT c.id AS client_id, c.code AS client_code, x.currency,
       COALESCE(SUM(x.outstanding_minor), 0) AS outstanding_minor,
       COALESCE(SUM(x.credit_minor), 0)      AS credit_minor
FROM client c
JOIN (
    SELECT client_id, currency, outstanding_minor, 0::BIGINT AS credit_minor
      FROM invoice WHERE status IN ('OPEN', 'PARTIALLY_PAID')
    UNION ALL
    SELECT client_id, currency, 0::BIGINT, unallocated_minor
      FROM bank_transaction WHERE client_id IS NOT NULL AND status = 'PARTIALLY_ALLOCATED'
) x ON x.client_id = c.id
GROUP BY c.id, c.code, x.currency;
