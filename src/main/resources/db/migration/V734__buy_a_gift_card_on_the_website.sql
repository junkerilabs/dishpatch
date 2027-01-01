-- KAN-500: a guest buys a gift card on the website. The card is made once the payment arrived, and
-- its code goes out by email.
ALTER TABLE gift_card_settings ADD COLUMN sold_online boolean NOT NULL DEFAULT false;

-- What a guest buys, from before the payment. gift_card_id is the card that it made; refunded is
-- what went back to the buyer's card afterwards.
CREATE TABLE gift_card_purchases (
    id              uuid           NOT NULL,
    tenant_id       uuid           NOT NULL,
    location_id     uuid           NOT NULL,
    amount          numeric(12, 2) NOT NULL,
    currency        text           NOT NULL,
    buyer_name      text           NOT NULL,
    buyer_email     text           NOT NULL,
    recipient       text,
    recipient_email text,
    message         text,
    external_id     text,
    gift_card_id    uuid,
    paid_at         timestamptz,
    refunded        numeric(12, 2) NOT NULL DEFAULT 0,
    version         bigint         NOT NULL DEFAULT 0,
    created_at      timestamptz    NOT NULL DEFAULT now(),
    updated_at      timestamptz    NOT NULL DEFAULT now(),
    CONSTRAINT pk_gift_card_purchases PRIMARY KEY (id),
    CONSTRAINT uq_gift_card_purchases_tenant_id_id UNIQUE (tenant_id, id),
    CONSTRAINT uq_gift_card_purchases_external_id UNIQUE (external_id),
    CONSTRAINT uq_gift_card_purchases_tenant_id_gift_card_id UNIQUE (tenant_id, gift_card_id),
    CONSTRAINT fk_gift_card_purchases_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE CASCADE,
    CONSTRAINT fk_gift_card_purchases_tenant_id_location_id FOREIGN KEY (tenant_id, location_id)
        REFERENCES locations (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_gift_card_purchases_tenant_id_gift_card_id FOREIGN KEY (tenant_id, gift_card_id)
        REFERENCES gift_cards (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT ck_gift_card_purchases_amount CHECK (amount > 0),
    CONSTRAINT ck_gift_card_purchases_refunded CHECK (refunded BETWEEN 0 AND amount),
    CONSTRAINT ck_gift_card_purchases_currency CHECK (currency ~ '^[A-Z]{3}$'),
    CONSTRAINT ck_gift_card_purchases_buyer_name CHECK (length(buyer_name) BETWEEN 1 AND 100),
    CONSTRAINT ck_gift_card_purchases_buyer_email CHECK (length(buyer_email) BETWEEN 3 AND 254),
    CONSTRAINT ck_gift_card_purchases_recipient CHECK (length(recipient) BETWEEN 1 AND 100),
    CONSTRAINT ck_gift_card_purchases_recipient_email
        CHECK (length(recipient_email) BETWEEN 3 AND 254),
    CONSTRAINT ck_gift_card_purchases_message CHECK (length(message) BETWEEN 1 AND 300),
    CONSTRAINT ck_gift_card_purchases_paid CHECK (
        (gift_card_id IS NULL) = (paid_at IS NULL)
        AND (paid_at IS NULL OR external_id IS NOT NULL)
        AND (refunded = 0 OR paid_at IS NOT NULL))
);

CREATE TRIGGER trg_gift_card_purchases_set_updated_at
    BEFORE UPDATE ON gift_card_purchases
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE INDEX ix_gift_card_purchases_tenant_id_location_id
    ON gift_card_purchases (tenant_id, location_id);

CALL isolate_tenant_rows('gift_card_purchases');

-- What a guest paid online has no drawer and no slip.
ALTER TABLE gift_card_entries DROP CONSTRAINT ck_gift_card_entries_way;
ALTER TABLE gift_card_entries ADD CONSTRAINT ck_gift_card_entries_way CHECK (
    (kind IN ('SOLD', 'ADDED', 'PAID_OUT')) = (way IS NOT NULL)
    AND (way IS NULL OR way IN ('CASH', 'CARD_MACHINE', 'STRIPE'))
    AND (way IS NOT DISTINCT FROM 'CASH') = (drawer_session_id IS NOT NULL));
