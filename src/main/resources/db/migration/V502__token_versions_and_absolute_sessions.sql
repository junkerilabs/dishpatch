-- Access tokens name the account's token version (KAN-249): a role, status or password change
-- raises it, so earlier tokens are refused at once. Refresh families get an absolute expiry
-- (KAN-250) that active refreshing cannot extend.

ALTER TABLE users
    ADD COLUMN token_version bigint NOT NULL DEFAULT 0,
    ADD CONSTRAINT ck_users_token_version CHECK (token_version >= 0);

ALTER TABLE platform_operators
    ADD COLUMN token_version bigint NOT NULL DEFAULT 0,
    ADD CONSTRAINT ck_platform_operators_token_version CHECK (token_version >= 0);

ALTER TABLE refresh_tokens ADD COLUMN family_expires_at timestamptz;
ALTER TABLE operator_refresh_tokens ADD COLUMN family_expires_at timestamptz;

-- Existing families are capped from their first token: 30 days for tenant users (the customer
-- cap; staff families from before this change get the same outer bound once) and 12 hours for
-- operators.
UPDATE refresh_tokens t
SET family_expires_at = first.created_at + interval '30 days'
FROM (SELECT family_id, min(created_at) AS created_at FROM refresh_tokens GROUP BY family_id) first
WHERE first.family_id = t.family_id;

UPDATE operator_refresh_tokens t
SET family_expires_at = first.created_at + interval '12 hours'
FROM (
    SELECT family_id, min(created_at) AS created_at
    FROM operator_refresh_tokens
    GROUP BY family_id
) first
WHERE first.family_id = t.family_id;

ALTER TABLE refresh_tokens ALTER COLUMN family_expires_at SET NOT NULL;
ALTER TABLE operator_refresh_tokens ALTER COLUMN family_expires_at SET NOT NULL;
