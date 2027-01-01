-- KAN-495: an owner or a manager adds an employee with a name and a PIN. Such a person works on the
-- restaurant's paired tills and signs in nowhere else, so they have no email until they are given
-- one. The same unique key holds: two people without an email are two accounts.
ALTER TABLE users ALTER COLUMN email DROP NOT NULL;

-- Nobody confirmed or was invited at an address that isn't there. Every existing row has an email,
-- so nothing has to be checked now.
ALTER TABLE users ADD CONSTRAINT ck_users_no_email
    CHECK (email IS NOT NULL OR (email_verified_at IS NULL AND invited_at IS NULL)) NOT VALID;
