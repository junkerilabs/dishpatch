-- Guest order lookup (KAN-208). A guest finds an order by its number and their email, or by the
-- link in an email about it. Every email gets its own link, and an earlier email's link keeps
-- working, as order pages linked from Square's and Toast's guest messages do; a link runs out 30
-- days after the order was placed. The token is random; only its SHA-256 hash is kept.
CREATE TABLE guest_order_links (
    id         uuid        NOT NULL,
    tenant_id  uuid        NOT NULL,
    order_id   uuid        NOT NULL,
    token_hash text        NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT pk_guest_order_links PRIMARY KEY (id),
    CONSTRAINT fk_guest_order_links_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE RESTRICT,
    CONSTRAINT fk_guest_order_links_tenant_id_order_id FOREIGN KEY (tenant_id, order_id)
        REFERENCES orders (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT uq_guest_order_links_tenant_id_token_hash UNIQUE (tenant_id, token_hash),
    CONSTRAINT ck_guest_order_links_token_hash CHECK (token_hash ~ '^[0-9a-f]{64}$')
);

CREATE INDEX ix_guest_order_links_tenant_id_order_id ON guest_order_links (tenant_id, order_id);

CREATE INDEX ix_orders_tenant_id_guest_email_order_number
    ON orders (tenant_id, guest_email, order_number)
    WHERE guest_email IS NOT NULL;

CREATE TRIGGER trg_guest_order_links_set_updated_at
    BEFORE UPDATE ON guest_order_links
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();
