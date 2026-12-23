-- Disputes customers opened with their bank against a card payment (KAN-223). Each row copies what
-- Stripe last reported about one dispute. When a dispute closes as lost, Dishpatch returns what is
-- left of its application fee to the restaurant, once; fee_settled_at says that was decided, and
-- fee_returned and fee_refund_id what went back. Disputes are financial records: nothing cascades
-- into them and they are never deleted.
CREATE TABLE disputes (
    id              uuid           NOT NULL,
    tenant_id       uuid           NOT NULL,
    payment_id      uuid           NOT NULL,
    order_id        uuid           NOT NULL,
    location_id     uuid           NOT NULL,
    -- The provider's id for the dispute, such as dp_123, and for the disputed charge.
    external_id     text           NOT NULL,
    charge_id       text           NOT NULL,
    amount          numeric(12, 2) NOT NULL,
    currency        text           NOT NULL,
    reason          text           NOT NULL,
    status          text           NOT NULL,
    evidence_due_by timestamptz,
    outcome         text,
    closed_at       timestamptz,
    fee_returned    numeric(12, 2) NOT NULL DEFAULT 0,
    fee_refund_id   text,
    fee_settled_at  timestamptz,
    created_at      timestamptz    NOT NULL DEFAULT now(),
    updated_at      timestamptz    NOT NULL DEFAULT now(),
    version         bigint         NOT NULL DEFAULT 0,
    CONSTRAINT pk_disputes PRIMARY KEY (id),
    CONSTRAINT uq_disputes_external_id UNIQUE (external_id),
    CONSTRAINT fk_disputes_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE RESTRICT,
    CONSTRAINT fk_disputes_tenant_id_payment_id FOREIGN KEY (tenant_id, payment_id)
        REFERENCES payments (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_disputes_tenant_id_order_id FOREIGN KEY (tenant_id, order_id)
        REFERENCES orders (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_disputes_tenant_id_location_id FOREIGN KEY (tenant_id, location_id)
        REFERENCES locations (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT ck_disputes_external_id CHECK (length(external_id) BETWEEN 1 AND 255),
    CONSTRAINT ck_disputes_charge_id CHECK (length(charge_id) BETWEEN 1 AND 255),
    CONSTRAINT ck_disputes_amount CHECK (amount >= 0),
    CONSTRAINT ck_disputes_currency CHECK (length(currency) = 3),
    CONSTRAINT ck_disputes_reason CHECK (length(reason) BETWEEN 1 AND 100),
    CONSTRAINT ck_disputes_status CHECK (status IN (
        'WARNING_NEEDS_RESPONSE', 'WARNING_UNDER_REVIEW', 'WARNING_CLOSED',
        'NEEDS_RESPONSE', 'UNDER_REVIEW', 'WON', 'LOST', 'PREVENTED')),
    CONSTRAINT ck_disputes_outcome CHECK (outcome IN ('WON', 'LOST', 'CLOSED')),
    CONSTRAINT ck_disputes_closed CHECK ((outcome IS NULL) = (closed_at IS NULL)),
    CONSTRAINT ck_disputes_fee_returned CHECK (fee_returned >= 0),
    CONSTRAINT ck_disputes_fee_refund_id CHECK (length(fee_refund_id) BETWEEN 1 AND 255),
    CONSTRAINT ck_disputes_version CHECK (version >= 0)
);

CREATE TRIGGER trg_disputes_set_updated_at
    BEFORE UPDATE ON disputes
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

-- An order's disputes, oldest first, and the foreign keys.
CREATE INDEX ix_disputes_tenant_id_order_id_created_at ON disputes (tenant_id, order_id, created_at);
CREATE INDEX ix_disputes_tenant_id_payment_id ON disputes (tenant_id, payment_id);
CREATE INDEX ix_disputes_tenant_id_location_id ON disputes (tenant_id, location_id);
