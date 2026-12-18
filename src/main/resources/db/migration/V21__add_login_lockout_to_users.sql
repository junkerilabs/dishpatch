-- Account lockout for sign-in (KAN-58). Each wrong password raises failed_login_count; from the
-- configured threshold on, locked_until moves forward, doubling each time up to a maximum. A
-- successful sign-in clears both. The application changes these columns only with single
-- UPDATE statements, so concurrent attempts cannot lose a count.
ALTER TABLE users
    ADD COLUMN failed_login_count integer NOT NULL DEFAULT 0,
    ADD COLUMN locked_until       timestamptz,
    ADD CONSTRAINT ck_users_failed_login_count CHECK (failed_login_count >= 0);
