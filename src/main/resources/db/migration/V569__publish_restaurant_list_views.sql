-- Published read models (ADR 0002) for the console's restaurant list (KAN-320): each open
-- location with its plan, whether its payouts are on, and the orders that count. The platform
-- module joins them to page every restaurant in one query, which a lookup in Java cannot do.

-- The location module's: every location that is not archived, with the plan it is on.
CREATE VIEW location_directory AS
SELECT l.id AS location_id,
       l.tenant_id,
       l.name,
       l.created_at AS opened_at,
       s.plan_id
  FROM locations l
  LEFT JOIN location_subscriptions s ON s.tenant_id = l.tenant_id AND s.location_id = l.id
 WHERE l.archived_at IS NULL;

-- The payment module's: whether a location's bank details let it be paid out, and since when it
-- has been connected or, once it disconnected, without them. A location that never connected an
-- account has no row.
CREATE VIEW payment_payout_directory AS
SELECT location_id,
       tenant_id,
       CASE WHEN payouts_enabled AND disconnected_at IS NULL THEN TRUE ELSE FALSE END AS payouts_on,
       COALESCE(disconnected_at, created_at) AS since
  FROM payment_accounts;

-- The order module's: the orders its own reports count, so not cancelled ones, nor online ones
-- that were never paid.
CREATE VIEW order_counted_orders AS
SELECT tenant_id, location_id, placed_at
  FROM orders
 WHERE status <> 'CANCELLED'
   AND NOT (payment_method = 'ONLINE' AND payment_status IN ('PENDING', 'FAILED'));

-- Read-only for the application: V24's default privileges grant writes on every new relation.
DO
$$
BEGIN
    EXECUTE format('REVOKE INSERT, UPDATE, DELETE ON location_directory, payment_payout_directory, order_counted_orders FROM %I',
                   '${runtime_role}');
END
$$;
