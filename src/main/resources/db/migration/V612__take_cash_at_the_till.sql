-- KAN-375: cash taken at a till, the change given, and the drawer it went into.
--
-- A drawer session runs from when staff put the opening cash in a till's drawer until they count it
-- (KAN-377). It is a financial record: nothing cascades into it and it is never deleted.
CREATE TABLE drawer_sessions (
    id            uuid           NOT NULL,
    tenant_id     uuid           NOT NULL,
    location_id   uuid           NOT NULL,
    device_id     uuid           NOT NULL,
    currency      text           NOT NULL,
    opening_float numeric(12, 2) NOT NULL,
    opened_by     uuid           NOT NULL,
    opened_at     timestamptz    NOT NULL,
    closed_at     timestamptz,
    created_at    timestamptz    NOT NULL DEFAULT now(),
    updated_at    timestamptz    NOT NULL DEFAULT now(),
    version       bigint         NOT NULL DEFAULT 0,
    CONSTRAINT pk_drawer_sessions PRIMARY KEY (id),
    CONSTRAINT uq_drawer_sessions_tenant_id_id UNIQUE (tenant_id, id),
    CONSTRAINT fk_drawer_sessions_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE RESTRICT,
    CONSTRAINT fk_drawer_sessions_tenant_id_location_id FOREIGN KEY (tenant_id, location_id)
        REFERENCES locations (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_drawer_sessions_tenant_id_device_id FOREIGN KEY (tenant_id, device_id)
        REFERENCES devices (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_drawer_sessions_tenant_id_opened_by FOREIGN KEY (tenant_id, opened_by)
        REFERENCES users (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT ck_drawer_sessions_currency CHECK (currency ~ '^[A-Z]{3}$'),
    CONSTRAINT ck_drawer_sessions_opening_float CHECK (opening_float >= 0),
    CONSTRAINT ck_drawer_sessions_closed_at CHECK (closed_at >= opened_at)
);

CREATE TRIGGER trg_drawer_sessions_set_updated_at
    BEFORE UPDATE ON drawer_sessions
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

-- One open session on each till, whoever asks at the same moment.
CREATE UNIQUE INDEX uq_drawer_sessions_tenant_id_device_id_open
    ON drawer_sessions (tenant_id, device_id) WHERE closed_at IS NULL;

-- A location's sessions, newest first, and the foreign keys.
CREATE INDEX ix_drawer_sessions_tenant_id_location_id_opened_at
    ON drawer_sessions (tenant_id, location_id, opened_at);
CREATE INDEX ix_drawer_sessions_tenant_id_device_id ON drawer_sessions (tenant_id, device_id);
CREATE INDEX ix_drawer_sessions_tenant_id_opened_by ON drawer_sessions (tenant_id, opened_by);

CALL isolate_tenant_rows('drawer_sessions');

DO
$$
BEGIN
    EXECUTE format('REVOKE DELETE ON drawer_sessions FROM %I', '${runtime_role}');
END
$$;

-- Cash is one more way an order's total arrives, so it is a payment like a card's, without a
-- provider's id. The person and the till have a place on every payment, for a card taken there too.
ALTER TABLE payments
    ALTER COLUMN external_id DROP NOT NULL,
    ADD COLUMN taken_by uuid,
    ADD COLUMN device_id uuid,
    ADD COLUMN drawer_session_id uuid,
    ADD COLUMN cash_given numeric(12, 2);

-- Every existing row passes the new checks, so nothing is checked now.
ALTER TABLE payments DROP CONSTRAINT ck_payments_provider;
ALTER TABLE payments ADD CONSTRAINT ck_payments_provider
    CHECK (provider IN ('STRIPE', 'CASH')) NOT VALID;
ALTER TABLE payments ADD CONSTRAINT ck_payments_cash
    CHECK (CASE WHEN provider = 'CASH'
                THEN external_id IS NULL AND taken_by IS NOT NULL AND device_id IS NOT NULL
                     AND drawer_session_id IS NOT NULL AND cash_given >= amount
                     AND cash_given IS NOT NULL
                ELSE external_id IS NOT NULL AND drawer_session_id IS NULL
                     AND cash_given IS NULL END) NOT VALID;
ALTER TABLE payments ADD CONSTRAINT fk_payments_tenant_id_taken_by
    FOREIGN KEY (tenant_id, taken_by) REFERENCES users (tenant_id, id)
    ON DELETE RESTRICT NOT VALID;
ALTER TABLE payments ADD CONSTRAINT fk_payments_tenant_id_device_id
    FOREIGN KEY (tenant_id, device_id) REFERENCES devices (tenant_id, id)
    ON DELETE RESTRICT NOT VALID;
ALTER TABLE payments ADD CONSTRAINT fk_payments_tenant_id_drawer_session_id
    FOREIGN KEY (tenant_id, drawer_session_id) REFERENCES drawer_sessions (tenant_id, id)
    ON DELETE RESTRICT NOT VALID;

-- Cash given back, from the drawer it came out of.
ALTER TABLE refunds
    ADD COLUMN device_id uuid,
    ADD COLUMN drawer_session_id uuid;
ALTER TABLE refunds ADD CONSTRAINT ck_refunds_drawer_session_id
    CHECK ((device_id IS NULL) = (drawer_session_id IS NULL)
           AND (drawer_session_id IS NULL OR external_id IS NULL)) NOT VALID;
ALTER TABLE refunds ADD CONSTRAINT fk_refunds_tenant_id_device_id
    FOREIGN KEY (tenant_id, device_id) REFERENCES devices (tenant_id, id)
    ON DELETE RESTRICT NOT VALID;
ALTER TABLE refunds ADD CONSTRAINT fk_refunds_tenant_id_drawer_session_id
    FOREIGN KEY (tenant_id, drawer_session_id) REFERENCES drawer_sessions (tenant_id, id)
    ON DELETE RESTRICT NOT VALID;

-- Built in one short scan while payments number in the thousands, like the one in V603.
CREATE INDEX ix_payments_tenant_id_taken_by ON payments (tenant_id, taken_by);
CREATE INDEX ix_payments_tenant_id_device_id ON payments (tenant_id, device_id);
CREATE INDEX ix_payments_tenant_id_drawer_session_id ON payments (tenant_id, drawer_session_id);
CREATE INDEX ix_refunds_tenant_id_device_id ON refunds (tenant_id, device_id);
CREATE INDEX ix_refunds_tenant_id_drawer_session_id ON refunds (tenant_id, drawer_session_id);

-- How the order was really paid replaces how the customer meant to pay.
ALTER TABLE orders DROP CONSTRAINT ck_orders_payment_method;
ALTER TABLE orders ADD CONSTRAINT ck_orders_payment_method
    CHECK (payment_method IN (
        'ONLINE', 'CASH_ON_PICKUP', 'CASH_ON_DELIVERY', 'CASH_AT_TILL')) NOT VALID;

-- As in V574, without cash, which costs nothing to process.
CREATE OR REPLACE VIEW payment_processing_fees WITH (security_invoker = true) AS
SELECT tenant_id,
       location_id,
       created_at AS paid_at,
       currency,
       estimated_processing_fee AS estimated_fee,
       actual_processing_fee AS actual_fee,
       processing_fee_difference AS difference
  FROM payments
 WHERE status = 'SUCCEEDED'
   AND provider = 'STRIPE';
