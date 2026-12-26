-- Customer account settings and deletion (KAN-69).
-- A phone number the person may add to their account, in E.164 form, and when a customer deleted
-- the account: the row stays for the orders and payments that name it, without personal data.
ALTER TABLE users
    ADD COLUMN phone      text,
    ADD COLUMN deleted_at timestamptz;

ALTER TABLE users
    ADD CONSTRAINT ck_users_phone CHECK (phone ~ '^\+[1-9][0-9]{1,14}$') NOT VALID,
    ADD CONSTRAINT ck_users_deleted_at
        CHECK (deleted_at IS NULL OR (status = 'DISABLED' AND phone IS NULL)) NOT VALID;

-- Whether the customer agreed to the restaurant's offers by email. Off until they turn it on.
ALTER TABLE customer_email_preferences
    ADD COLUMN marketing_emails boolean NOT NULL DEFAULT false;
