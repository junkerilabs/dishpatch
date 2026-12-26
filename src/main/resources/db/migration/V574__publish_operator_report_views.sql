-- Published read models (ADR 0002) for the operators' fee reports (KAN-235, KAN-236). The platform
-- module sums them across restaurants.

-- The location module's: every location, archived ones too, because their orders stay in the
-- reports, with the time zone its days and months are in.
CREATE VIEW location_names AS
SELECT id AS location_id,
       tenant_id,
       name,
       time_zone
  FROM locations;

-- The payment module's: what the processor charged for each payment that went through, next to
-- the order's estimate. The actual fee and the difference are null until Stripe reports them.
CREATE VIEW payment_processing_fees AS
SELECT tenant_id,
       location_id,
       created_at AS paid_at,
       currency,
       estimated_processing_fee AS estimated_fee,
       actual_processing_fee AS actual_fee,
       processing_fee_difference AS difference
  FROM payments
 WHERE status = 'SUCCEEDED';

-- The order module's view of the orders its reports count (V571) gains what each order came to and
-- the Dishpatch fee it was placed with. Replacing a view keeps its columns, order and grants.
CREATE OR REPLACE VIEW order_counted_orders AS
SELECT tenant_id,
       location_id,
       placed_at,
       currency,
       payment_method,
       total,
       dishpatch_fee,
       no_dishpatch_fee_reason
  FROM orders
 WHERE status <> 'CANCELLED'
   AND NOT (payment_method = 'ONLINE' AND payment_status IN ('PENDING', 'FAILED'));

-- Read-only for the application: V24's default privileges grant writes on every new relation.
DO
$$
BEGIN
    EXECUTE format('REVOKE INSERT, UPDATE, DELETE ON location_names, payment_processing_fees FROM %I',
                   '${runtime_role}');
END
$$;
