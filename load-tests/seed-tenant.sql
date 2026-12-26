-- Creates the load test's tenant, its owner and its customers, which the API has no endpoint for
-- without email links. run.sh runs this against the throwaway database of one load-test run, never
-- against a real environment. psql variables: tenant (slug), owner_email, owner_password,
-- customers (how many), customer_password (passwords generated for each run).
\set ON_ERROR_STOP on

-- Only for hashing the passwords below, in the bcrypt format the application still reads. The
-- first sign-in checks it and replaces it with Argon2id (KAN-189), so it costs more CPU than later
-- ones; PostgreSQL can't make an Argon2id hash itself.
CREATE EXTENSION IF NOT EXISTS pgcrypto;

BEGIN;

INSERT INTO tenants (id, slug, name)
VALUES (gen_random_uuid(), :'tenant', 'Load test restaurants');

INSERT INTO users (id, tenant_id, email, password_hash, name, email_verified_at)
SELECT gen_random_uuid(), t.id, :'owner_email',
       '{bcrypt}' || crypt(:'owner_password', gen_salt('bf', 12)), 'Load test owner', now()
FROM tenants t
WHERE t.slug = :'tenant';

INSERT INTO user_roles (id, tenant_id, user_id, role)
SELECT gen_random_uuid(), u.tenant_id, u.id, 'OWNER'
FROM users u
JOIN tenants t ON t.id = u.tenant_id
WHERE t.slug = :'tenant';

-- Customers with verified email addresses, which ordering and loyalty need (KAN-241). All share
-- one hash, so seeding costs one bcrypt round however many there are; Requests.customerEmail
-- names them the same way.
WITH hash AS (SELECT '{bcrypt}' || crypt(:'customer_password', gen_salt('bf', 12)) AS value),
     customer AS (
       INSERT INTO users (id, tenant_id, email, password_hash, name, email_verified_at)
       SELECT gen_random_uuid(), t.id, 'customer-' || n || '@load-test.invalid', hash.value,
              'Load test customer ' || n, now()
       FROM tenants t, hash, generate_series(1, :customers) AS n
       WHERE t.slug = :'tenant'
       RETURNING id, tenant_id)
INSERT INTO user_roles (id, tenant_id, user_id, role)
SELECT gen_random_uuid(), tenant_id, id, 'CUSTOMER'
FROM customer;

COMMIT;
