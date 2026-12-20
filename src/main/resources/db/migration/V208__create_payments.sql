-- Card payments (KAN-111). Each row is one attempt to collect an order's total through the
-- location's own payment provider account. A new attempt starts only when the previous one was
-- cancelled, so an order has at most one live attempt. Payments are financial records: nothing
-- cascades into them and they are never deleted.

CREATE TABLE payments (
    id          uuid           NOT NULL,
    tenant_id   uuid           NOT NULL,
    order_id    uuid           NOT NULL,
    location_id uuid           NOT NULL,
    attempt     integer        NOT NULL,
    provider    text           NOT NULL,
    -- The provider's id for the attempt, such as a Stripe PaymentIntent id.
    external_id text           NOT NULL,
    status      text           NOT NULL,
    amount      numeric(12, 2) NOT NULL,
    currency    text           NOT NULL,
    created_at  timestamptz    NOT NULL DEFAULT now(),
    updated_at  timestamptz    NOT NULL DEFAULT now(),
    version     bigint         NOT NULL DEFAULT 0,
    CONSTRAINT pk_payments PRIMARY KEY (id),
    CONSTRAINT fk_payments_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE RESTRICT,
    CONSTRAINT fk_payments_tenant_id_order_id FOREIGN KEY (tenant_id, order_id)
        REFERENCES orders (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_payments_tenant_id_location_id FOREIGN KEY (tenant_id, location_id)
        REFERENCES locations (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT uq_payments_tenant_id_order_id_attempt UNIQUE (tenant_id, order_id, attempt),
    CONSTRAINT uq_payments_provider_external_id UNIQUE (provider, external_id),
    CONSTRAINT ck_payments_attempt CHECK (attempt >= 1),
    CONSTRAINT ck_payments_provider CHECK (provider IN ('STRIPE')),
    CONSTRAINT ck_payments_external_id CHECK (length(external_id) BETWEEN 1 AND 255),
    CONSTRAINT ck_payments_status CHECK (status IN (
        'REQUIRES_PAYMENT_METHOD', 'REQUIRES_CONFIRMATION', 'REQUIRES_ACTION', 'PROCESSING',
        'REQUIRES_CAPTURE', 'CANCELED', 'SUCCEEDED'
    )),
    CONSTRAINT ck_payments_amount CHECK (amount > 0),
    CONSTRAINT ck_payments_currency CHECK (currency ~ '^[A-Z]{3}$')
);

CREATE TRIGGER trg_payments_set_updated_at
    BEFORE UPDATE ON payments
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

-- A location's payments, newest first, and the foreign key to locations.
CREATE INDEX ix_payments_tenant_id_location_id_created_at
    ON payments (tenant_id, location_id, created_at);
