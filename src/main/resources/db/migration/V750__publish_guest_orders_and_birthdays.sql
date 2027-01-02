-- Published read models (ADR 0002) for the automatic offer emails (KAN-515). The marketing module
-- picks its guests from them, one restaurant at a time, and reads what their codes brought in.

-- The order module's: the orders its reports count, each with the address it belongs to. That is the
-- one on the order, or the account's. An order with no address is nobody's and stays out.
CREATE VIEW order_guest_orders WITH (security_invoker = true) AS
SELECT o.tenant_id,
       o.id AS order_id,
       o.location_id,
       COALESCE(o.guest_email, u.email) AS email,
       o.placed_at,
       o.currency,
       o.total - o.refunded_amount AS kept,
       o.coupon_id
  FROM orders o
  LEFT JOIN identity_user_directory u
    ON u.tenant_id = o.tenant_id
   AND u.user_id = o.customer_id
 WHERE o.status <> 'CANCELLED'
   AND NOT (o.payment_method = 'ONLINE' AND o.payment_status IN ('PENDING', 'FAILED'))
   AND COALESCE(o.guest_email, u.email) IS NOT NULL;

-- The loyalty module's: the birthdays guests entered in their accounts, and since when they stand.
CREATE VIEW loyalty_birthdays WITH (security_invoker = true) AS
SELECT m.tenant_id,
       m.user_id,
       u.email,
       m.birth_month,
       m.birth_day,
       m.birthday_set_at
  FROM loyalty_members m
  JOIN identity_user_directory u
    ON u.tenant_id = m.tenant_id
   AND u.user_id = m.user_id
 WHERE m.birth_month IS NOT NULL
   AND m.birth_day IS NOT NULL
   AND u.active
   AND u.email IS NOT NULL;

-- Read-only for the application: V24's default privileges grant writes on every new relation.
DO
$$
BEGIN
    EXECUTE format('REVOKE INSERT, UPDATE, DELETE ON order_guest_orders, loyalty_birthdays FROM %I',
                   '${runtime_role}');
END
$$;
