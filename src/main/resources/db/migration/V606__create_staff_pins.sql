-- A short PIN a staff member enters on a paired till to work there as themselves (KAN-363). Only a
-- keyed hash is kept. The restaurant's own key is stored encrypted, so neither the hashes nor this
-- database alone gives a PIN away.
CREATE TABLE staff_pins (
    id         uuid        NOT NULL,
    tenant_id  uuid        NOT NULL,
    user_id    uuid        NOT NULL,
    pin_hash   text        NOT NULL,
    changed_at timestamptz NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT pk_staff_pins PRIMARY KEY (id),
    CONSTRAINT uq_staff_pins_tenant_id_id UNIQUE (tenant_id, id),
    CONSTRAINT uq_staff_pins_tenant_id_user_id UNIQUE (tenant_id, user_id),
    -- A PIN names one person in the restaurant.
    CONSTRAINT uq_staff_pins_tenant_id_pin_hash UNIQUE (tenant_id, pin_hash),
    CONSTRAINT fk_staff_pins_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE CASCADE,
    CONSTRAINT fk_staff_pins_tenant_id_user_id FOREIGN KEY (tenant_id, user_id)
        REFERENCES users (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT ck_staff_pins_pin_hash CHECK (pin_hash ~ '^[0-9a-f]{64}$')
);

CREATE TRIGGER trg_staff_pins_set_updated_at
    BEFORE UPDATE ON staff_pins
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CALL isolate_tenant_rows('staff_pins');

ALTER TABLE staff_sign_in_settings ADD COLUMN pin_key_ciphertext text;

-- Wrong PINs are counted on the device they are entered on, and lock PIN entry there until a
-- manager unlocks it.
ALTER TABLE devices
    ADD COLUMN wrong_pins integer NOT NULL DEFAULT 0,
    ADD COLUMN first_wrong_pin_at timestamptz,
    ADD COLUMN pin_locked_at timestamptz;

-- A manager's PIN lets another person do one thing once. The row keeps both people.
CREATE TABLE staff_approvals (
    id           uuid        NOT NULL,
    tenant_id    uuid        NOT NULL,
    device_id    uuid        NOT NULL,
    action       text        NOT NULL,
    order_id     uuid,
    requested_by uuid        NOT NULL,
    approved_by  uuid        NOT NULL,
    expires_at   timestamptz NOT NULL,
    used_at      timestamptz,
    created_at   timestamptz NOT NULL DEFAULT now(),
    updated_at   timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT pk_staff_approvals PRIMARY KEY (id),
    CONSTRAINT uq_staff_approvals_tenant_id_id UNIQUE (tenant_id, id),
    CONSTRAINT fk_staff_approvals_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE CASCADE,
    CONSTRAINT fk_staff_approvals_tenant_id_device_id FOREIGN KEY (tenant_id, device_id)
        REFERENCES devices (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT fk_staff_approvals_tenant_id_requested_by FOREIGN KEY (tenant_id, requested_by)
        REFERENCES users (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT fk_staff_approvals_tenant_id_approved_by FOREIGN KEY (tenant_id, approved_by)
        REFERENCES users (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT ck_staff_approvals_action CHECK (action IN ('CANCEL_ORDER', 'DISCOUNT', 'CASH_DRAWER'))
);

CREATE TRIGGER trg_staff_approvals_set_updated_at
    BEFORE UPDATE ON staff_approvals
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

-- The foreign keys.
CREATE INDEX ix_staff_approvals_tenant_id_device_id ON staff_approvals (tenant_id, device_id);
CREATE INDEX ix_staff_approvals_tenant_id_requested_by ON staff_approvals (tenant_id, requested_by);
CREATE INDEX ix_staff_approvals_tenant_id_approved_by ON staff_approvals (tenant_id, approved_by);

CALL isolate_tenant_rows('staff_approvals');

-- Which paired device something was done on. It names the device and outlives it, as actor_id does
-- the person.
ALTER TABLE audit_events ADD COLUMN device_id uuid;
