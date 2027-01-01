-- KAN-500: gift cards. A restaurant sells one at a till; it pays for orders at any of its locations
-- until nothing is left. It never expires and no fee is taken from it, which every state allows.
--
-- The code is what the guest has. It is found by its hash, and kept encrypted so that it can be
-- printed again. balance can't go below zero, whatever two tills do at the same moment.
CREATE TABLE gift_cards (
    id             uuid           NOT NULL,
    tenant_id      uuid           NOT NULL,
    location_id    uuid           NOT NULL,
    code_hash      text           NOT NULL,
    code_encrypted text           NOT NULL,
    last_four      text           NOT NULL,
    currency       text           NOT NULL,
    balance        numeric(12, 2) NOT NULL,
    recipient      text,
    blocked_at     timestamptz,
    replaced_by    uuid,
    version        bigint         NOT NULL DEFAULT 0,
    created_at     timestamptz    NOT NULL DEFAULT now(),
    updated_at     timestamptz    NOT NULL DEFAULT now(),
    CONSTRAINT pk_gift_cards PRIMARY KEY (id),
    CONSTRAINT uq_gift_cards_tenant_id_id UNIQUE (tenant_id, id),
    CONSTRAINT uq_gift_cards_tenant_id_code_hash UNIQUE (tenant_id, code_hash),
    CONSTRAINT fk_gift_cards_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE CASCADE,
    CONSTRAINT fk_gift_cards_tenant_id_location_id FOREIGN KEY (tenant_id, location_id)
        REFERENCES locations (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_gift_cards_tenant_id_replaced_by FOREIGN KEY (tenant_id, replaced_by)
        REFERENCES gift_cards (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT ck_gift_cards_last_four CHECK (last_four ~ '^[2-9A-Z]{4}$'),
    CONSTRAINT ck_gift_cards_currency CHECK (currency ~ '^[A-Z]{3}$'),
    CONSTRAINT ck_gift_cards_balance CHECK (balance >= 0),
    CONSTRAINT ck_gift_cards_recipient CHECK (length(btrim(recipient)) BETWEEN 1 AND 100),
    CONSTRAINT ck_gift_cards_replaced CHECK (
        replaced_by IS NULL OR (blocked_at IS NOT NULL AND balance = 0 AND replaced_by <> id))
);

CREATE TRIGGER trg_gift_cards_set_updated_at
    BEFORE UPDATE ON gift_cards
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE INDEX ix_gift_cards_tenant_id_created_at ON gift_cards (tenant_id, created_at DESC);
CREATE INDEX ix_gift_cards_tenant_id_last_four ON gift_cards (tenant_id, last_four);
CREATE INDEX ix_gift_cards_tenant_id_location_id ON gift_cards (tenant_id, location_id);
CREATE INDEX ix_gift_cards_tenant_id_replaced_by ON gift_cards (tenant_id, replaced_by);

CALL isolate_tenant_rows('gift_cards');

-- Payments with a gift card name it. Each new check allows everything the old one did, so nothing
-- is checked now. Payments number in the thousands, so the index holds them up for one short scan.
ALTER TABLE payments
    ADD COLUMN gift_card_id uuid,
    ADD CONSTRAINT fk_payments_tenant_id_gift_card_id
        FOREIGN KEY (tenant_id, gift_card_id) REFERENCES gift_cards (tenant_id, id)
        ON DELETE RESTRICT NOT VALID,
    ADD CONSTRAINT ck_payments_gift_card
        CHECK ((provider = 'GIFT_CARD') = (gift_card_id IS NOT NULL)) NOT VALID;
CREATE INDEX ix_payments_tenant_id_gift_card_id ON payments (tenant_id, gift_card_id);
ALTER TABLE payments DROP CONSTRAINT ck_payments_provider;
ALTER TABLE payments ADD CONSTRAINT ck_payments_provider
    CHECK (provider IN (
        'STRIPE', 'CASH', 'CARD_MACHINE', 'GRUBHUB', 'DOORDASH', 'UBER_EATS',
        'CUSTOM_TENDER', 'GIFT_CARD')) NOT VALID;
ALTER TABLE payments DROP CONSTRAINT ck_payments_card_reference;
ALTER TABLE payments ADD CONSTRAINT ck_payments_card_reference
    CHECK (card_reference IS NULL
           OR (provider IN ('CARD_MACHINE', 'GIFT_CARD')
               AND card_reference ~ '^[A-Za-z0-9-]{1,10}$')
           OR (provider IN ('GRUBHUB', 'DOORDASH', 'UBER_EATS', 'CUSTOM_TENDER')
               AND card_reference ~ '^[A-Za-z0-9#-]{1,20}$')) NOT VALID;
ALTER TABLE orders DROP CONSTRAINT ck_orders_payment_method;
ALTER TABLE orders ADD CONSTRAINT ck_orders_payment_method
    CHECK (payment_method IN (
        'ONLINE', 'CASH_ON_PICKUP', 'CASH_ON_DELIVERY', 'CASH_AT_TILL', 'CARD_AT_TILL',
        'GRUBHUB', 'DOORDASH', 'UBER_EATS', 'ELSEWHERE', 'CUSTOM_TENDER', 'SPLIT',
        'GIFT_CARD')) NOT VALID;

-- Everything that ever moved a card's balance, and what the guest gave for it. amount is negative
-- for what came off; balance_after is what was left then; person is empty for the platform's own
-- support.
CREATE TABLE gift_card_entries (
    id                uuid           NOT NULL,
    tenant_id         uuid           NOT NULL,
    gift_card_id      uuid           NOT NULL,
    location_id       uuid           NOT NULL,
    kind              text           NOT NULL,
    amount            numeric(12, 2) NOT NULL,
    balance_after     numeric(12, 2) NOT NULL,
    way               text,
    reference         text,
    order_id          uuid,
    payment_id        uuid,
    refund_id         uuid,
    other_card_id     uuid,
    person            uuid,
    device_id         uuid,
    drawer_session_id uuid,
    created_at        timestamptz    NOT NULL DEFAULT now(),
    updated_at        timestamptz    NOT NULL DEFAULT now(),
    CONSTRAINT pk_gift_card_entries PRIMARY KEY (id),
    CONSTRAINT uq_gift_card_entries_tenant_id_id UNIQUE (tenant_id, id),
    -- A payment or a refund moves a balance once.
    CONSTRAINT uq_gift_card_entries_tenant_id_payment_id UNIQUE (tenant_id, payment_id),
    CONSTRAINT uq_gift_card_entries_tenant_id_refund_id UNIQUE (tenant_id, refund_id),
    CONSTRAINT fk_gift_card_entries_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE CASCADE,
    CONSTRAINT fk_gift_card_entries_tenant_id_gift_card_id FOREIGN KEY (tenant_id, gift_card_id)
        REFERENCES gift_cards (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT fk_gift_card_entries_tenant_id_other_card_id
        FOREIGN KEY (tenant_id, other_card_id)
        REFERENCES gift_cards (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_gift_card_entries_tenant_id_location_id FOREIGN KEY (tenant_id, location_id)
        REFERENCES locations (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_gift_card_entries_tenant_id_order_id FOREIGN KEY (tenant_id, order_id)
        REFERENCES orders (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_gift_card_entries_tenant_id_payment_id FOREIGN KEY (tenant_id, payment_id)
        REFERENCES payments (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_gift_card_entries_tenant_id_refund_id FOREIGN KEY (tenant_id, refund_id)
        REFERENCES refunds (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_gift_card_entries_tenant_id_person FOREIGN KEY (tenant_id, person)
        REFERENCES users (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_gift_card_entries_tenant_id_drawer_session_id
        FOREIGN KEY (tenant_id, drawer_session_id)
        REFERENCES drawer_sessions (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT ck_gift_card_entries_kind CHECK (kind IN (
        'SOLD', 'ADDED', 'SPENT', 'PUT_BACK', 'PAID_OUT', 'MOVED_IN', 'MOVED_OUT')),
    CONSTRAINT ck_gift_card_entries_amount CHECK (
        CASE WHEN kind IN ('SPENT', 'PAID_OUT', 'MOVED_OUT') THEN amount < 0 ELSE amount > 0 END),
    CONSTRAINT ck_gift_card_entries_balance_after CHECK (balance_after >= 0),
    -- Money changed hands for what was sold, added or paid out, in cash or on the card machine.
    CONSTRAINT ck_gift_card_entries_way CHECK (
        (kind IN ('SOLD', 'ADDED', 'PAID_OUT')) = (way IS NOT NULL)
        AND (way IS NULL OR way IN ('CASH', 'CARD_MACHINE'))
        AND (way IS NOT DISTINCT FROM 'CASH') = (drawer_session_id IS NOT NULL)),
    CONSTRAINT ck_gift_card_entries_reference CHECK (
        reference IS NULL OR (way = 'CARD_MACHINE' AND reference ~ '^[A-Za-z0-9-]{1,10}$')),
    CONSTRAINT ck_gift_card_entries_source CHECK (
        (kind = 'SPENT') = (payment_id IS NOT NULL)
        AND (kind = 'PUT_BACK') = (refund_id IS NOT NULL)
        AND (kind IN ('SPENT', 'PUT_BACK')) = (order_id IS NOT NULL)
        AND (kind IN ('MOVED_IN', 'MOVED_OUT')) = (other_card_id IS NOT NULL))
);

CREATE TRIGGER trg_gift_card_entries_set_updated_at
    BEFORE UPDATE ON gift_card_entries
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE INDEX ix_gift_card_entries_tenant_id_gift_card_id
    ON gift_card_entries (tenant_id, gift_card_id, created_at);
CREATE INDEX ix_gift_card_entries_tenant_id_other_card_id
    ON gift_card_entries (tenant_id, other_card_id);
CREATE INDEX ix_gift_card_entries_tenant_id_location_id
    ON gift_card_entries (tenant_id, location_id, created_at);
CREATE INDEX ix_gift_card_entries_tenant_id_order_id ON gift_card_entries (tenant_id, order_id);
CREATE INDEX ix_gift_card_entries_tenant_id_person ON gift_card_entries (tenant_id, person);
CREATE INDEX ix_gift_card_entries_tenant_id_drawer_session_id
    ON gift_card_entries (tenant_id, drawer_session_id);

CALL isolate_tenant_rows('gift_card_entries');

-- Whether the restaurant's tills sell gift cards. No row means no. Cards that are out are taken
-- either way, because the guest has paid for them.
CREATE TABLE gift_card_settings (
    id            uuid        NOT NULL,
    tenant_id     uuid        NOT NULL,
    sold_at_tills boolean     NOT NULL,
    version       bigint      NOT NULL DEFAULT 0,
    created_at    timestamptz NOT NULL DEFAULT now(),
    updated_at    timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT pk_gift_card_settings PRIMARY KEY (id),
    CONSTRAINT uq_gift_card_settings_tenant_id UNIQUE (tenant_id),
    CONSTRAINT fk_gift_card_settings_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE CASCADE
);

CREATE TRIGGER trg_gift_card_settings_set_updated_at
    BEFORE UPDATE ON gift_card_settings
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CALL isolate_tenant_rows('gift_card_settings');

-- Selling a card, adding to it and paying it out happen once however often a till asks.
ALTER TABLE idempotency_keys DROP CONSTRAINT ck_idempotency_keys_operation;
ALTER TABLE idempotency_keys ADD CONSTRAINT ck_idempotency_keys_operation CHECK (operation IN (
    'CREATE_ORDER', 'CREATE_PAYMENT', 'REFUND_ORDER', 'CREATE_RESERVATION',
    'MOVE_DRAWER_CASH', 'MOVE_GIFT_CARD')) NOT VALID;

-- The slip that the guest takes home, for no order.
ALTER TABLE print_jobs DROP CONSTRAINT ck_print_jobs_document;
ALTER TABLE print_jobs ADD CONSTRAINT ck_print_jobs_document CHECK (document IN (
    'KITCHEN_TICKET', 'CUSTOMER_RECEIPT', 'TEST_PAGE', 'DRAWER_REPORT', 'DAY_SALES',
    'GIFT_CARD')) NOT VALID;
ALTER TABLE print_jobs DROP CONSTRAINT ck_print_jobs_order_id;
ALTER TABLE print_jobs ADD CONSTRAINT ck_print_jobs_order_id
    CHECK ((order_id IS NULL) = (document IN (
        'TEST_PAGE', 'DRAWER_REPORT', 'DAY_SALES', 'GIFT_CARD')))
    NOT VALID;
