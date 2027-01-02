-- The website's own key for a purchase, so that one that is sent again after a lost answer finds the
-- first instead of starting a second payment. Empty for a website that sends none.
ALTER TABLE gift_card_purchases
    ADD COLUMN request_key text,
    ADD CONSTRAINT ck_gift_card_purchases_request_key
        CHECK (length(request_key) BETWEEN 16 AND 255) NOT VALID;

CREATE UNIQUE INDEX uq_gift_card_purchases_tenant_id_request_key
    ON gift_card_purchases (tenant_id, request_key)
    WHERE request_key IS NOT NULL;
