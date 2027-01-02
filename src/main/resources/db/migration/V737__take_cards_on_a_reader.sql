-- KAN-374: a till charges a card on a Stripe reader (S710) at the counter. Like an online card it is
-- a Stripe payment with its own id and its refund goes through Stripe; like a payment at a till it
-- says who took it and where, and pays an order or a part of it.
--
-- Each new check allows everything the old one did, so nothing is checked now.

-- Stripe's own record of where a location's readers stand, made with the first reader. Stripe keeps
-- the readers themselves.
ALTER TABLE payment_accounts
    ADD COLUMN terminal_location_id text,
    ADD CONSTRAINT ck_payment_accounts_terminal_location_id
        CHECK (length(terminal_location_id) BETWEEN 1 AND 255) NOT VALID;

ALTER TABLE payments DROP CONSTRAINT ck_payments_provider;
ALTER TABLE payments ADD CONSTRAINT ck_payments_provider
    CHECK (provider IN (
        'STRIPE', 'CASH', 'CARD_MACHINE', 'GRUBHUB', 'DOORDASH', 'UBER_EATS', 'CUSTOM_TENDER',
        'GIFT_CARD', 'CARD_READER')) NOT VALID;
ALTER TABLE payments DROP CONSTRAINT ck_payments_cash;
ALTER TABLE payments ADD CONSTRAINT ck_payments_cash
    CHECK (CASE provider
                WHEN 'CASH'
                THEN external_id IS NULL AND taken_by IS NOT NULL AND device_id IS NOT NULL
                     AND drawer_session_id IS NOT NULL AND cash_given >= amount
                     AND cash_given IS NOT NULL
                WHEN 'STRIPE'
                THEN external_id IS NOT NULL AND drawer_session_id IS NULL AND cash_given IS NULL
                WHEN 'CARD_READER'
                THEN external_id IS NOT NULL AND taken_by IS NOT NULL AND device_id IS NOT NULL
                     AND drawer_session_id IS NULL AND cash_given IS NULL
                ELSE external_id IS NULL AND taken_by IS NOT NULL AND device_id IS NOT NULL
                     AND drawer_session_id IS NULL AND cash_given IS NULL END) NOT VALID;
ALTER TABLE payments DROP CONSTRAINT ck_payments_card_reference;
ALTER TABLE payments ADD CONSTRAINT ck_payments_card_reference
    CHECK (card_reference IS NULL
           OR (provider IN ('CARD_MACHINE', 'GIFT_CARD')
               AND card_reference ~ '^[A-Za-z0-9-]{1,10}$')
           OR (provider IN ('GRUBHUB', 'DOORDASH', 'UBER_EATS', 'CUSTOM_TENDER')
               AND card_reference ~ '^[A-Za-z0-9#-]{1,20}$')
           -- The card's brand and last four digits, as Stripe reports them.
           OR (provider = 'CARD_READER' AND card_reference ~ '^[A-Za-z0-9 ]{1,40}$')) NOT VALID;
ALTER TABLE payments DROP CONSTRAINT ck_payments_tip;
ALTER TABLE payments ADD CONSTRAINT ck_payments_tip
    CHECK (tip = 0
           OR (tip > 0 AND tip < amount AND provider IN ('CARD_MACHINE', 'CARD_READER'))) NOT VALID;

-- Which reader the payment went to, and the till's own key for the request that started it, so that
-- a request sent twice finds the payment of the first one.
ALTER TABLE payments
    ADD COLUMN card_reader_id text,
    ADD COLUMN request_key text,
    -- The chip's application and its id, which the card networks want on a receipt.
    ADD COLUMN card_application text,
    ADD CONSTRAINT ck_payments_card_application
        CHECK (card_application IS NULL
               OR (provider = 'CARD_READER' AND card_application ~ '^[ -~]{1,80}$')) NOT VALID,
    ADD CONSTRAINT ck_payments_card_reader_id
        CHECK ((provider = 'CARD_READER') = (card_reader_id IS NOT NULL)
               AND length(card_reader_id) BETWEEN 1 AND 255) NOT VALID,
    ADD CONSTRAINT ck_payments_request_key
        CHECK ((provider = 'CARD_READER') = (request_key IS NOT NULL)
               AND length(request_key) BETWEEN 1 AND 255) NOT VALID;

-- An order waits for one card at a time, and so does a reader: Stripe would let a second payment
-- take the place of the first on the reader's screen. Payments number in the thousands, so these
-- hold them up for one short scan.
CREATE UNIQUE INDEX uq_payments_tenant_id_order_id_on_reader
    ON payments (tenant_id, order_id)
    WHERE provider = 'CARD_READER' AND status NOT IN ('SUCCEEDED', 'CANCELED');
CREATE UNIQUE INDEX uq_payments_tenant_id_card_reader_id_open
    ON payments (tenant_id, card_reader_id)
    WHERE provider = 'CARD_READER' AND status NOT IN ('SUCCEEDED', 'CANCELED');
CREATE UNIQUE INDEX uq_payments_tenant_id_order_id_request_key
    ON payments (tenant_id, order_id, request_key)
    WHERE request_key IS NOT NULL;

-- A refund that staff ask for at a till and Stripe sends back names both the till and Stripe's id.
ALTER TABLE refunds DROP CONSTRAINT ck_refunds_drawer_session_id;
ALTER TABLE refunds ADD CONSTRAINT ck_refunds_drawer_session_id
    CHECK (drawer_session_id IS NULL OR device_id IS NOT NULL) NOT VALID;
