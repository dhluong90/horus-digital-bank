-- #641: a bill counts under one limit type, BILL_PAYMENT. Until now the app's bills (order type SG_BILL) were counted with own transfers
-- (INTERNAL_TRANSFER), and the back office stored caps on bills as SG_BILL, where no payment looked.
-- 1. What bills already used today (and yesterday, for a clock on either side of midnight) moves to the BILL_PAYMENT counter: the
--    reservations and their counted amounts together, so nothing is lost or counted twice. Older days are never read again and stay.
-- 2. Caps, waiting cap proposals and own limits stored as SG_BILL take the name BILL_PAYMENT, figures untouched. Where a row of that name
--    exists already both stay, and the service applies the stricter.
-- Publish the new pay-limits rule set first, then deploy this release: a bill reserved under the old rules after this runs would count
-- with own transfers again until the rule set is published.
-- The tables are locked for the short time this takes, so a release still running never sees half a move. A lock not granted in 5 seconds
-- fails the migration with nothing changed; start the service again.
-- Rollback (nothing is lost): keep the names, the previous release reads BILL_PAYMENT rows as it always did. To put today's usage back,
-- run step 1 with the two limit types swapped.
SET LOCAL lock_timeout = '5s';
LOCK TABLE pay_limit_counter, pay_limit_reservation IN ACCESS EXCLUSIVE MODE;

CREATE TEMPORARY TABLE bill_reservation ON COMMIT DROP AS
SELECT r.tenant_id, r.reservation_id, r.party_id, r.business_date, r.currency, r.amount_minor,
       r.status IN ('RESERVED', 'CONSUMED') AS counted
  FROM pay_limit_reservation r
  JOIN pay_order o ON o.tenant_id = r.tenant_id AND o.payment_id = r.payment_id
 WHERE r.limit_type = 'INTERNAL_TRANSFER' AND o.payment_type = 'SG_BILL' AND r.business_date >= current_date - 1;

INSERT INTO pay_limit_counter (tenant_id, party_id, limit_type, business_date, currency, reserved_minor, updated_at)
SELECT tenant_id, party_id, 'BILL_PAYMENT', business_date, currency, sum(amount_minor), now()
  FROM bill_reservation WHERE counted
 GROUP BY tenant_id, party_id, business_date, currency
ON CONFLICT (tenant_id, party_id, limit_type, business_date, currency)
DO UPDATE SET reserved_minor = pay_limit_counter.reserved_minor + EXCLUDED.reserved_minor, updated_at = EXCLUDED.updated_at;

UPDATE pay_limit_counter c
   SET reserved_minor = greatest(c.reserved_minor - b.moved, 0), updated_at = now()
  FROM (SELECT tenant_id, party_id, business_date, currency, sum(amount_minor) AS moved
          FROM bill_reservation WHERE counted
         GROUP BY tenant_id, party_id, business_date, currency) b
 WHERE c.tenant_id = b.tenant_id AND c.party_id = b.party_id AND c.business_date = b.business_date AND c.currency = b.currency
   AND c.limit_type = 'INTERNAL_TRANSFER';

UPDATE pay_limit_reservation r
   SET limit_type = 'BILL_PAYMENT'
  FROM bill_reservation b
 WHERE r.tenant_id = b.tenant_id AND r.reservation_id = b.reservation_id;

UPDATE pay_bank_limit_cap c SET limit_type = 'BILL_PAYMENT'
 WHERE c.limit_type = 'SG_BILL'
   AND NOT EXISTS (SELECT 1 FROM pay_bank_limit_cap x
                    WHERE x.tenant_id = c.tenant_id AND x.limit_type = 'BILL_PAYMENT' AND x.channel = c.channel);

UPDATE pay_bank_limit_change SET limit_type = 'BILL_PAYMENT' WHERE limit_type = 'SG_BILL' AND status = 'PENDING_APPROVAL';

UPDATE pay_customer_limit c SET limit_type = 'BILL_PAYMENT'
 WHERE c.limit_type = 'SG_BILL'
   AND NOT EXISTS (SELECT 1 FROM pay_customer_limit x
                    WHERE x.tenant_id = c.tenant_id AND x.party_id = c.party_id AND x.limit_type = 'BILL_PAYMENT');
