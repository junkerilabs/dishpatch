-- Creates the load test's tenant and its owner, which the API has no endpoint for. run.sh runs
-- this against the throwaway database of one load-test run, never against a real environment.
-- psql variables: tenant (slug), owner_email, owner_password (generated for each run).
\set ON_ERROR_STOP on

-- Only for hashing the owner's password below, in the bcrypt format and at the cost (12) the
-- application writes, so a sign-in costs the same CPU as in production.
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

COMMIT;
