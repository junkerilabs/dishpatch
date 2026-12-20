-- Guest order lookup (KAN-208). A guest finds an order by its number and their email, or by the
-- link in their confirmation email. The link's token is random; only its SHA-256 hash is kept.
ALTER TABLE orders
    ADD COLUMN guest_lookup_token_hash text,
    ADD CONSTRAINT ck_orders_guest_lookup_token_hash
        CHECK (guest_lookup_token_hash IS NULL
               OR (customer_id IS NULL AND guest_lookup_token_hash ~ '^[0-9a-f]{64}$'));

CREATE UNIQUE INDEX uq_orders_tenant_id_guest_lookup_token_hash
    ON orders (tenant_id, guest_lookup_token_hash)
    WHERE guest_lookup_token_hash IS NOT NULL;

CREATE INDEX ix_orders_tenant_id_guest_email_order_number
    ON orders (tenant_id, guest_email, order_number)
    WHERE guest_email IS NOT NULL;
