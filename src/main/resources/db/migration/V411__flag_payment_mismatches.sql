-- Payment verification (KAN-112). A payment whose provider report does not match its order, such
-- as a different amount, is flagged for staff instead of marking the order paid.

ALTER TABLE payments
    ADD COLUMN flag_reason text,
    ADD COLUMN flagged_at  timestamptz,
    ADD CONSTRAINT ck_payments_flag_reason CHECK (length(flag_reason) BETWEEN 1 AND 500),
    -- A flag always says why and when.
    ADD CONSTRAINT ck_payments_flagged CHECK ((flag_reason IS NULL) = (flagged_at IS NULL));
