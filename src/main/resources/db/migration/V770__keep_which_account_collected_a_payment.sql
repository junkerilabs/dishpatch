-- A payment keeps the Stripe account that collected it, so that reading, cancelling and refunding it
-- go there whatever account its location has by then.
ALTER TABLE payments
    ADD COLUMN provider_account_id text,
    ADD CONSTRAINT ck_payments_provider_account_id
        CHECK (provider_account_id IS NULL
               OR (provider IN ('STRIPE', 'CARD_READER')
                   AND length(provider_account_id) BETWEEN 1 AND 255)) NOT VALID,
    -- False for money that arrived and pays for nothing: the order was paid already, or it was not
    -- what the order came to. It goes back to the card, and the order never counts it.
    ADD COLUMN counted boolean NOT NULL DEFAULT true,
    -- While a card is being priced and charged, no other card may change what the payment collects.
    ADD COLUMN confirming_until timestamptz;

-- Until now a location has had one account only.
UPDATE payments p
   SET provider_account_id = a.external_id
  FROM payment_accounts a
 WHERE a.tenant_id = p.tenant_id
   AND a.location_id = p.location_id
   AND a.provider = 'STRIPE'
   AND p.provider IN ('STRIPE', 'CARD_READER');

-- Nobody asks for a payment that counts for nothing to go back, so that refund names no one.
ALTER TABLE refunds DROP CONSTRAINT ck_refunds_requested_by;
ALTER TABLE refunds ADD CONSTRAINT ck_refunds_requested_by
    CHECK (CASE WHEN source = 'DISHPATCH' AND kind = 'DIFFERENCE'
                THEN requested_by IS NULL OR requested_by_operator IS NULL
                WHEN source = 'DISHPATCH'
                THEN (requested_by IS NULL) <> (requested_by_operator IS NULL)
                ELSE requested_by IS NULL AND requested_by_operator IS NULL END) NOT VALID;
