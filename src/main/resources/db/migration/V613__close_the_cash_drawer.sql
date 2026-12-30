-- KAN-377: counting a till's drawer at the end of a shift, and the cash that goes in and out of it
-- without a sale.

-- What a closed session came to. The figures are kept, not worked out again: the orders and
-- payments behind them are archived one day, and a count is compared with what was expected then.
ALTER TABLE drawer_sessions
    ADD COLUMN closed_by uuid,
    ADD COLUMN close_approved_by uuid,
    ADD COLUMN counted numeric(12, 2),
    ADD COLUMN expected numeric(12, 2),
    ADD COLUMN cash_sales numeric(12, 2),
    ADD COLUMN cash_sale_count integer,
    ADD COLUMN cash_refunds numeric(12, 2),
    ADD COLUMN cash_refund_count integer,
    ADD COLUMN paid_in numeric(12, 2),
    ADD COLUMN paid_out numeric(12, 2),
    ADD COLUMN no_sale_count integer,
    ADD COLUMN discounts numeric(12, 2),
    ADD COLUMN discounted_orders integer,
    ADD COLUMN cancelled_amount numeric(12, 2),
    ADD COLUMN cancelled_orders integer;

ALTER TABLE drawer_sessions ADD CONSTRAINT fk_drawer_sessions_tenant_id_closed_by
    FOREIGN KEY (tenant_id, closed_by) REFERENCES users (tenant_id, id) ON DELETE RESTRICT;
ALTER TABLE drawer_sessions ADD CONSTRAINT fk_drawer_sessions_tenant_id_close_approved_by
    FOREIGN KEY (tenant_id, close_approved_by) REFERENCES users (tenant_id, id) ON DELETE RESTRICT;
ALTER TABLE drawer_sessions ADD CONSTRAINT ck_drawer_sessions_closing
    CHECK (num_nonnulls(closed_at, closed_by, counted, expected, cash_sales, cash_sale_count,
                        cash_refunds, cash_refund_count, paid_in, paid_out, no_sale_count,
                        discounts, discounted_orders, cancelled_amount, cancelled_orders)
               IN (0, 15)
           AND (close_approved_by IS NULL OR closed_at IS NOT NULL));
ALTER TABLE drawer_sessions ADD CONSTRAINT ck_drawer_sessions_counted CHECK (counted >= 0);

CREATE INDEX ix_drawer_sessions_tenant_id_closed_by ON drawer_sessions (tenant_id, closed_by);
CREATE INDEX ix_drawer_sessions_tenant_id_close_approved_by
    ON drawer_sessions (tenant_id, close_approved_by);

-- Cash put in or taken out without a sale, and the drawer opened for none. A financial record like
-- the session.
CREATE TABLE drawer_movements (
    id                uuid           NOT NULL,
    tenant_id         uuid           NOT NULL,
    drawer_session_id uuid           NOT NULL,
    kind              text           NOT NULL,
    amount            numeric(12, 2) NOT NULL,
    reason            text           NOT NULL,
    made_by           uuid           NOT NULL,
    approved_by       uuid,
    created_at        timestamptz    NOT NULL DEFAULT now(),
    updated_at        timestamptz    NOT NULL DEFAULT now(),
    CONSTRAINT pk_drawer_movements PRIMARY KEY (id),
    CONSTRAINT fk_drawer_movements_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE RESTRICT,
    CONSTRAINT fk_drawer_movements_tenant_id_drawer_session_id
        FOREIGN KEY (tenant_id, drawer_session_id)
        REFERENCES drawer_sessions (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_drawer_movements_tenant_id_made_by FOREIGN KEY (tenant_id, made_by)
        REFERENCES users (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_drawer_movements_tenant_id_approved_by FOREIGN KEY (tenant_id, approved_by)
        REFERENCES users (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT ck_drawer_movements_kind CHECK (kind IN ('PAY_IN', 'PAY_OUT', 'NO_SALE')),
    CONSTRAINT ck_drawer_movements_amount
        CHECK (CASE WHEN kind = 'NO_SALE' THEN amount = 0 ELSE amount > 0 END),
    CONSTRAINT ck_drawer_movements_reason CHECK (length(btrim(reason)) BETWEEN 1 AND 200)
);

CREATE TRIGGER trg_drawer_movements_set_updated_at
    BEFORE UPDATE ON drawer_movements
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE INDEX ix_drawer_movements_tenant_id_drawer_session_id_created_at
    ON drawer_movements (tenant_id, drawer_session_id, created_at);
CREATE INDEX ix_drawer_movements_tenant_id_made_by ON drawer_movements (tenant_id, made_by);
CREATE INDEX ix_drawer_movements_tenant_id_approved_by ON drawer_movements (tenant_id, approved_by);

CALL isolate_tenant_rows('drawer_movements');

DO
$$
BEGIN
    EXECUTE format('REVOKE DELETE ON drawer_movements FROM %I', '${runtime_role}');
END
$$;

-- The till whose drawer is plugged into this printer, for sites where the till can't open it. The
-- printer opens it when cash goes in or out. Empty for every printer until a manager says so.
ALTER TABLE printers ADD COLUMN drawer_device_id uuid;
ALTER TABLE printers ADD CONSTRAINT fk_printers_tenant_id_drawer_device_id
    FOREIGN KEY (tenant_id, drawer_device_id) REFERENCES devices (tenant_id, id)
    ON DELETE RESTRICT;
CREATE INDEX ix_printers_tenant_id_drawer_device_id ON printers (tenant_id, drawer_device_id);

-- The close-out report prints on the receipt printers and belongs to no order.
ALTER TABLE print_jobs DROP CONSTRAINT ck_print_jobs_document;
ALTER TABLE print_jobs ADD CONSTRAINT ck_print_jobs_document CHECK (document IN (
    'KITCHEN_TICKET', 'CUSTOMER_RECEIPT', 'TEST_PAGE', 'DRAWER_REPORT')) NOT VALID;
ALTER TABLE print_jobs DROP CONSTRAINT ck_print_jobs_order_id;
ALTER TABLE print_jobs ADD CONSTRAINT ck_print_jobs_order_id
    CHECK ((order_id IS NULL) = (document IN ('TEST_PAGE', 'DRAWER_REPORT'))) NOT VALID;

-- A cash movement sent twice moves cash once.
ALTER TABLE idempotency_keys DROP CONSTRAINT ck_idempotency_keys_operation;
ALTER TABLE idempotency_keys ADD CONSTRAINT ck_idempotency_keys_operation CHECK (operation IN (
    'CREATE_ORDER', 'CREATE_PAYMENT', 'REFUND_ORDER', 'CREATE_RESERVATION',
    'MOVE_DRAWER_CASH')) NOT VALID;
