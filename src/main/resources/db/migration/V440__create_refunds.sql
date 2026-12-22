-- Refunds (KAN-117). Staff ask for a refund of a whole order, an amount or some items; each request
-- is recorded as pending, sent to the payment provider by a worker task, and settled from the
-- provider's answer (KAN-118). Refunds are financial records: nothing cascades into them and they
-- are never deleted.

-- Lets other tenant-owned tables point at a payment together with its tenant.
ALTER TABLE payments ADD CONSTRAINT uq_payments_tenant_id_id UNIQUE (tenant_id, id);

CREATE TABLE refunds (
    id                uuid           NOT NULL,
    tenant_id         uuid           NOT NULL,
    order_id          uuid           NOT NULL,
    payment_id        uuid           NOT NULL,
    location_id       uuid           NOT NULL,
    kind              text           NOT NULL,
    amount            numeric(12, 2) NOT NULL,
    currency          text           NOT NULL,
    -- Whether this refund leaves the customer with everything back, fees and tip included.
    paid_back_in_full boolean        NOT NULL,
    reason            text           NOT NULL,
    status            text           NOT NULL DEFAULT 'PENDING',
    -- The provider's id for the refund, once it has one.
    external_id       text,
    failure_reason    text,
    requested_by      uuid           NOT NULL,
    created_at        timestamptz    NOT NULL DEFAULT now(),
    updated_at        timestamptz    NOT NULL DEFAULT now(),
    version           bigint         NOT NULL DEFAULT 0,
    CONSTRAINT pk_refunds PRIMARY KEY (id),
    CONSTRAINT fk_refunds_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE RESTRICT,
    CONSTRAINT fk_refunds_tenant_id_order_id FOREIGN KEY (tenant_id, order_id)
        REFERENCES orders (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_refunds_tenant_id_payment_id FOREIGN KEY (tenant_id, payment_id)
        REFERENCES payments (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_refunds_tenant_id_location_id FOREIGN KEY (tenant_id, location_id)
        REFERENCES locations (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_refunds_tenant_id_requested_by FOREIGN KEY (tenant_id, requested_by)
        REFERENCES users (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT uq_refunds_tenant_id_id UNIQUE (tenant_id, id),
    CONSTRAINT uq_refunds_external_id UNIQUE (external_id),
    CONSTRAINT ck_refunds_kind CHECK (kind IN ('FULL', 'AMOUNT', 'ITEMS')),
    CONSTRAINT ck_refunds_amount CHECK (amount > 0),
    CONSTRAINT ck_refunds_currency CHECK (currency ~ '^[A-Z]{3}$'),
    CONSTRAINT ck_refunds_reason CHECK (length(btrim(reason)) BETWEEN 1 AND 500),
    CONSTRAINT ck_refunds_status CHECK (status IN ('PENDING', 'SUCCEEDED', 'FAILED')),
    CONSTRAINT ck_refunds_external_id CHECK (length(external_id) BETWEEN 1 AND 255),
    CONSTRAINT ck_refunds_failure_reason CHECK (length(failure_reason) BETWEEN 1 AND 500)
);

CREATE TRIGGER trg_refunds_set_updated_at
    BEFORE UPDATE ON refunds
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

-- An order's refunds, oldest first, and the foreign key to orders.
CREATE INDEX ix_refunds_tenant_id_order_id_created_at ON refunds (tenant_id, order_id, created_at);
CREATE INDEX ix_refunds_tenant_id_payment_id ON refunds (tenant_id, payment_id);
CREATE INDEX ix_refunds_tenant_id_location_id ON refunds (tenant_id, location_id);
CREATE INDEX ix_refunds_tenant_id_requested_by ON refunds (tenant_id, requested_by);

-- The units an item refund gives back, per order line.
CREATE TABLE refund_items (
    id            uuid        NOT NULL,
    tenant_id     uuid        NOT NULL,
    refund_id     uuid        NOT NULL,
    order_item_id uuid        NOT NULL,
    units         integer     NOT NULL,
    created_at    timestamptz NOT NULL DEFAULT now(),
    updated_at    timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT pk_refund_items PRIMARY KEY (id),
    CONSTRAINT fk_refund_items_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE RESTRICT,
    CONSTRAINT fk_refund_items_tenant_id_refund_id FOREIGN KEY (tenant_id, refund_id)
        REFERENCES refunds (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT fk_refund_items_tenant_id_order_item_id FOREIGN KEY (tenant_id, order_item_id)
        REFERENCES order_items (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT uq_refund_items_tenant_id_refund_id_order_item_id
        UNIQUE (tenant_id, refund_id, order_item_id),
    CONSTRAINT ck_refund_items_units CHECK (units > 0)
);

CREATE TRIGGER trg_refund_items_set_updated_at
    BEFORE UPDATE ON refund_items
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE INDEX ix_refund_items_tenant_id_order_item_id ON refund_items (tenant_id, order_item_id);

-- Asking for a refund takes an idempotency key, like placing an order.
ALTER TABLE idempotency_keys
    DROP CONSTRAINT ck_idempotency_keys_operation,
    ADD CONSTRAINT ck_idempotency_keys_operation
        CHECK (operation IN ('CREATE_ORDER', 'CREATE_PAYMENT', 'REFUND_ORDER'));
