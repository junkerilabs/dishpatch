-- Each card payment records the application fee it sends Dishpatch (KAN-222): the order's snapshot
-- Dishpatch fee, zero when the order has none, and Stripe's id for the fee once Stripe creates it
-- with the charge.
ALTER TABLE payments ADD COLUMN application_fee numeric(12, 2) NOT NULL DEFAULT 0;
ALTER TABLE payments ADD COLUMN application_fee_id text;

ALTER TABLE payments ADD CONSTRAINT ck_payments_application_fee
    CHECK (application_fee >= 0 AND application_fee < amount);
ALTER TABLE payments ADD CONSTRAINT ck_payments_application_fee_id
    CHECK (length(application_fee_id) BETWEEN 1 AND 255);
