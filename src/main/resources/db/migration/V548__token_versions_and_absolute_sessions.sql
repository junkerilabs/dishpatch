-- Access tokens name the account's token version (KAN-249): a role, status or password change
-- raises it, so earlier tokens are refused at once. Refresh families get an absolute expiry
-- (KAN-250) that active refreshing cannot extend.

ALTER TABLE users
    ADD COLUMN token_version bigint NOT NULL DEFAULT 0,
    ADD CONSTRAINT ck_users_token_version CHECK (token_version >= 0);

ALTER TABLE platform_operators
    ADD COLUMN token_version bigint NOT NULL DEFAULT 0,
    ADD CONSTRAINT ck_platform_operators_token_version CHECK (token_version >= 0);

-- Nullable in this release, so the previous version, which writes no family expiry, keeps working
-- during a rolling deploy or after a rollback (expand, then contract in a later release). A family
-- without one ends when its current token does: rotating it carries that time forward as the cap.
ALTER TABLE refresh_tokens ADD COLUMN family_expires_at timestamptz;
ALTER TABLE operator_refresh_tokens ADD COLUMN family_expires_at timestamptz;
