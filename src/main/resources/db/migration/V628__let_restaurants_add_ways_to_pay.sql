-- KAN-461: a location's own ways to pay, such as a local delivery service or a house gift voucher.
-- Staff take them at a till like a card on the restaurant's own machine: nothing is charged and no
-- drawer changes. One that is hidden keeps its row, because the payments made with it name it.
CREATE TABLE custom_tenders (
    id          uuid        NOT NULL,
    tenant_id   uuid        NOT NULL,
    location_id uuid        NOT NULL,
    name        text        NOT NULL,
    shown       boolean     NOT NULL,
    sort_order  integer     NOT NULL,
    version     bigint      NOT NULL DEFAULT 0,
    created_at  timestamptz NOT NULL DEFAULT now(),
    updated_at  timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT pk_custom_tenders PRIMARY KEY (id),
    CONSTRAINT uq_custom_tenders_tenant_id_id UNIQUE (tenant_id, id),
    CONSTRAINT fk_custom_tenders_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE CASCADE,
    CONSTRAINT fk_custom_tenders_tenant_id_location_id FOREIGN KEY (tenant_id, location_id)
        REFERENCES locations (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT ck_custom_tenders_name CHECK (length(btrim(name)) BETWEEN 1 AND 24),
    CONSTRAINT ck_custom_tenders_sort_order CHECK (sort_order >= 0)
);

CREATE TRIGGER trg_custom_tenders_set_updated_at
    BEFORE UPDATE ON custom_tenders
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE UNIQUE INDEX uq_custom_tenders_tenant_id_location_id_name
    ON custom_tenders (tenant_id, location_id, lower(name));

CALL isolate_tenant_rows('custom_tenders');

ALTER TABLE payments
    ADD COLUMN custom_tender_id uuid,
    ADD CONSTRAINT fk_payments_tenant_id_custom_tender_id
        FOREIGN KEY (tenant_id, custom_tender_id)
        REFERENCES custom_tenders (tenant_id, id) ON DELETE RESTRICT NOT VALID,
    ADD CONSTRAINT ck_payments_custom_tender
        CHECK ((provider = 'CUSTOM_TENDER') = (custom_tender_id IS NOT NULL)) NOT VALID;

-- Almost no payment has one, so this is small and holds up payments for one short scan.
CREATE INDEX ix_payments_tenant_id_custom_tender_id
    ON payments (tenant_id, custom_tender_id) WHERE custom_tender_id IS NOT NULL;

-- Each new check allows everything the old one did, so nothing is checked now.
ALTER TABLE payments DROP CONSTRAINT ck_payments_provider;
ALTER TABLE payments ADD CONSTRAINT ck_payments_provider
    CHECK (provider IN (
        'STRIPE', 'CASH', 'CARD_MACHINE', 'GRUBHUB', 'DOORDASH', 'UBER_EATS',
        'CUSTOM_TENDER')) NOT VALID;
ALTER TABLE payments DROP CONSTRAINT ck_payments_card_reference;
ALTER TABLE payments ADD CONSTRAINT ck_payments_card_reference
    CHECK (card_reference IS NULL
           OR (provider = 'CARD_MACHINE' AND card_reference ~ '^[A-Za-z0-9-]{1,10}$')
           OR (provider IN ('GRUBHUB', 'DOORDASH', 'UBER_EATS', 'CUSTOM_TENDER')
               AND card_reference ~ '^[A-Za-z0-9#-]{1,20}$')) NOT VALID;

-- The order keeps the name it was paid under. The payment holds the foreign key.
ALTER TABLE orders
    ADD COLUMN custom_tender_id uuid,
    ADD COLUMN custom_tender_name text,
    ADD CONSTRAINT ck_orders_custom_tender
        CHECK ((payment_method = 'CUSTOM_TENDER') = (custom_tender_id IS NOT NULL)
               AND (custom_tender_id IS NULL) = (custom_tender_name IS NULL)) NOT VALID;
-- ELSEWHERE is for orders made outside, which V626 brings; the list names it so that it keeps it.
ALTER TABLE orders DROP CONSTRAINT ck_orders_payment_method;
ALTER TABLE orders ADD CONSTRAINT ck_orders_payment_method
    CHECK (payment_method IN (
        'ONLINE', 'CASH_ON_PICKUP', 'CASH_ON_DELIVERY', 'CASH_AT_TILL', 'CARD_AT_TILL',
        'GRUBHUB', 'DOORDASH', 'UBER_EATS', 'ELSEWHERE', 'CUSTOM_TENDER')) NOT VALID;
