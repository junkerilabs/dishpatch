-- Access tokens name the account's token version (KAN-249): a role, status or password change
-- raises it, so earlier tokens are refused at once. Refresh families get an absolute expiry
-- (KAN-250) that active refreshing cannot extend.

ALTER TABLE users
    ADD COLUMN token_version bigint NOT NULL DEFAULT 0,
    ADD CONSTRAINT ck_users_token_version CHECK (token_version >= 0);

ALTER TABLE platform_operators
    ADD COLUMN token_version bigint NOT NULL DEFAULT 0,
    ADD CONSTRAINT ck_platform_operators_token_version CHECK (token_version >= 0);

-- The default keeps older code working on a rollback: it inserts without the column and gets the
-- insert time, so such a family ends at its next refresh instead of failing to insert. Existing
-- families are then capped from their first token: 30 days for tenant users (the customer cap;
-- staff families from before this change get the same outer bound once) and 12 hours for
-- operators.
ALTER TABLE refresh_tokens
    ADD COLUMN family_expires_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP;
ALTER TABLE operator_refresh_tokens
    ADD COLUMN family_expires_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP;

UPDATE refresh_tokens
SET family_expires_at = (
    SELECT MIN(earlier.created_at)
    FROM refresh_tokens earlier
    WHERE earlier.family_id = refresh_tokens.family_id
) + INTERVAL '30' DAY;

UPDATE operator_refresh_tokens
SET family_expires_at = (
    SELECT MIN(earlier.created_at)
    FROM operator_refresh_tokens earlier
    WHERE earlier.family_id = operator_refresh_tokens.family_id
) + INTERVAL '12' HOUR;
