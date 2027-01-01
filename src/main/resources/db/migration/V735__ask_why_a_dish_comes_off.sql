-- KAN-508: a dish that the kitchen already has comes off an order with a reason, and with a manager's
-- approval where the owner wants one.

-- On by itself, as cancelling a whole order needs a manager too. Only an owner changes it.
ALTER TABLE locations
    ADD COLUMN taking_off_needs_manager boolean NOT NULL DEFAULT true;

-- What came off, for the day's report. It names the dish and the order's number itself, so it stays
-- when the order is archived, and has no foreign key to it.
CREATE TABLE taken_off_dishes (
    id           uuid           NOT NULL,
    tenant_id    uuid           NOT NULL,
    location_id  uuid           NOT NULL,
    order_id     uuid           NOT NULL,
    order_number text           NOT NULL,
    dish         text           NOT NULL,
    quantity     integer        NOT NULL,
    -- What they cost on the order, before discounts and tax.
    amount       numeric(12, 2) NOT NULL,
    currency     text           NOT NULL,
    -- Empty for a platform operator, who is none of the restaurant's users.
    taken_off_by uuid,
    -- Empty when a manager or an owner did it, or the location asks for none.
    approved_by  uuid,
    reason       text           NOT NULL,
    taken_off_at timestamptz    NOT NULL,
    created_at   timestamptz    NOT NULL DEFAULT now(),
    updated_at   timestamptz    NOT NULL DEFAULT now(),
    CONSTRAINT pk_taken_off_dishes PRIMARY KEY (id),
    CONSTRAINT fk_taken_off_dishes_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE RESTRICT,
    CONSTRAINT fk_taken_off_dishes_tenant_id_location_id FOREIGN KEY (tenant_id, location_id)
        REFERENCES locations (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_taken_off_dishes_tenant_id_taken_off_by FOREIGN KEY (tenant_id, taken_off_by)
        REFERENCES users (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_taken_off_dishes_tenant_id_approved_by FOREIGN KEY (tenant_id, approved_by)
        REFERENCES users (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT ck_taken_off_dishes_quantity CHECK (quantity > 0),
    CONSTRAINT ck_taken_off_dishes_amount CHECK (amount >= 0),
    CONSTRAINT ck_taken_off_dishes_reason CHECK (length(btrim(reason)) BETWEEN 1 AND 200)
);

CREATE TRIGGER trg_taken_off_dishes_set_updated_at
    BEFORE UPDATE ON taken_off_dishes
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE INDEX ix_taken_off_dishes_tenant_id_location_id_taken_off_at
    ON taken_off_dishes (tenant_id, location_id, taken_off_at);
CREATE INDEX ix_taken_off_dishes_tenant_id_taken_off_by
    ON taken_off_dishes (tenant_id, taken_off_by);
CREATE INDEX ix_taken_off_dishes_tenant_id_approved_by
    ON taken_off_dishes (tenant_id, approved_by);

CALL isolate_tenant_rows('taken_off_dishes');

DO
$$
BEGIN
    EXECUTE format('REVOKE DELETE ON taken_off_dishes FROM %I', '${runtime_role}');
END
$$;

-- A manager approves it. Every existing row passes, so nothing is checked now.
ALTER TABLE staff_approvals DROP CONSTRAINT ck_staff_approvals_action;
ALTER TABLE staff_approvals ADD CONSTRAINT ck_staff_approvals_action CHECK (
    action IN ('CANCEL_ORDER', 'DISCOUNT', 'CASH_DRAWER', 'CLOSE_DRAWER', 'REOPEN_DRAWER',
               'SERVICE_CHARGE', 'TAX_EXEMPT', 'TAKE_OFF_DISH')) NOT VALID;
