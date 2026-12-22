-- Who pays the fees on a location's online card orders (KAN-221, Stripe Connect plan). Only a
-- platform operator changes it. Every existing and new location starts with the customer paying
-- the Dishpatch fee, the product owner's default (Dec 21). Standard SQL only.
ALTER TABLE locations
    ADD COLUMN fee_payer text NOT NULL DEFAULT 'CUSTOMER_PLATFORM_FEE';

ALTER TABLE locations
    ADD CONSTRAINT ck_locations_fee_payer
        CHECK (fee_payer IN ('RESTAURANT', 'CUSTOMER_PLATFORM_FEE', 'CUSTOMER_ALL'));
