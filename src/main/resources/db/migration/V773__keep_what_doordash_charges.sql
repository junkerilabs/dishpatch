-- What a DoorDash delivery costs the restaurant, beside what its guest paid for it. Amounts are in
-- the order's currency. Empty for deliveries booked before this, and until DoorDash says.
ALTER TABLE deliveries
    ADD COLUMN currency text,
    -- The delivery fee the guest paid when the driver was booked.
    ADD COLUMN guest_fee numeric(12, 2),
    -- DoorDash's fee, without the tip, and the tip it passes on, as DoorDash last reported them.
    ADD COLUMN fee numeric(12, 2),
    ADD COLUMN tip numeric(12, 2),
    ADD CONSTRAINT ck_deliveries_currency CHECK (currency ~ '^[A-Z]{3}$') NOT VALID,
    ADD CONSTRAINT ck_deliveries_amounts
        CHECK (guest_fee >= 0 AND fee >= 0 AND tip >= 0
            AND (currency IS NOT NULL OR num_nonnulls(guest_fee, fee, tip) = 0)) NOT VALID;
