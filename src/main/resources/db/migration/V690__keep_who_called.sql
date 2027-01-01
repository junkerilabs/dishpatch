-- Caller ID: the calls that reach a location's phone line, so that a till shows who is calling and
-- staff can call back whoever they missed. Whatever hears the line reports them, so nothing here
-- depends on one kind of box or phone service.

-- Off until a manager switches it on. A report also locks this row, so two tills that hear the same
-- ring make one call of it.
CREATE TABLE caller_id_settings (
    id          uuid        NOT NULL,
    tenant_id   uuid        NOT NULL,
    location_id uuid        NOT NULL,
    active      boolean     NOT NULL,
    created_at  timestamptz NOT NULL DEFAULT now(),
    updated_at  timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT pk_caller_id_settings PRIMARY KEY (id),
    CONSTRAINT uq_caller_id_settings_tenant_id_location_id UNIQUE (tenant_id, location_id),
    CONSTRAINT fk_caller_id_settings_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE CASCADE,
    CONSTRAINT fk_caller_id_settings_tenant_id_location_id FOREIGN KEY (tenant_id, location_id)
        REFERENCES locations (tenant_id, id) ON DELETE CASCADE
);

CREATE TRIGGER trg_caller_id_settings_set_updated_at
    BEFORE UPDATE ON caller_id_settings
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CALL isolate_tenant_rows('caller_id_settings');

-- One row for each call. A nightly task deletes it after 90 days.
CREATE TABLE phone_calls (
    id          uuid        NOT NULL,
    tenant_id   uuid        NOT NULL,
    location_id uuid        NOT NULL,
    -- Empty when the caller hides their number.
    phone       text,
    -- What the phone company calls them, which may be wrong.
    caller_name text,
    line        text,
    started_at  timestamptz NOT NULL,
    answered_at timestamptz,
    ended_at    timestamptz,
    -- When nobody has to call back any more, for a call that was missed.
    settled_at  timestamptz,
    order_id    uuid,
    created_at  timestamptz NOT NULL DEFAULT now(),
    updated_at  timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT pk_phone_calls PRIMARY KEY (id),
    CONSTRAINT fk_phone_calls_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE CASCADE,
    CONSTRAINT fk_phone_calls_tenant_id_location_id FOREIGN KEY (tenant_id, location_id)
        REFERENCES locations (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT fk_phone_calls_tenant_id_order_id FOREIGN KEY (tenant_id, order_id)
        REFERENCES orders (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT ck_phone_calls_phone CHECK (phone ~ '^\+[1-9][0-9]{1,14}$'),
    CONSTRAINT ck_phone_calls_caller_name CHECK (length(btrim(caller_name)) BETWEEN 1 AND 100),
    CONSTRAINT ck_phone_calls_line CHECK (length(btrim(line)) BETWEEN 1 AND 40)
);

CREATE TRIGGER trg_phone_calls_set_updated_at
    BEFORE UPDATE ON phone_calls
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE INDEX ix_phone_calls_tenant_id_location_id_started_at
    ON phone_calls (tenant_id, location_id, started_at DESC);
CREATE INDEX ix_phone_calls_tenant_id_phone ON phone_calls (tenant_id, phone);
CREATE INDEX ix_phone_calls_tenant_id_order_id ON phone_calls (tenant_id, order_id);
CREATE INDEX ix_phone_calls_started_at ON phone_calls (started_at);

CALL isolate_tenant_rows('phone_calls');

-- What staff wrote down about a caller.
CREATE TABLE phone_customers (
    id          uuid        NOT NULL,
    tenant_id   uuid        NOT NULL,
    location_id uuid        NOT NULL,
    phone       text        NOT NULL,
    name        text        NOT NULL,
    note        text,
    created_at  timestamptz NOT NULL DEFAULT now(),
    updated_at  timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT pk_phone_customers PRIMARY KEY (id),
    CONSTRAINT uq_phone_customers_tenant_id_location_id_phone
        UNIQUE (tenant_id, location_id, phone),
    CONSTRAINT fk_phone_customers_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE CASCADE,
    CONSTRAINT fk_phone_customers_tenant_id_location_id FOREIGN KEY (tenant_id, location_id)
        REFERENCES locations (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT ck_phone_customers_phone CHECK (phone ~ '^\+[1-9][0-9]{1,14}$'),
    CONSTRAINT ck_phone_customers_name CHECK (length(btrim(name)) BETWEEN 1 AND 100),
    CONSTRAINT ck_phone_customers_note CHECK (length(btrim(note)) BETWEEN 1 AND 300)
);

CREATE TRIGGER trg_phone_customers_set_updated_at
    BEFORE UPDATE ON phone_customers
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CALL isolate_tenant_rows('phone_customers');

-- A ringing phone waits for this, so it can't read every order.
CREATE INDEX ix_orders_tenant_id_location_id_guest_phone
    ON orders (tenant_id, location_id, guest_phone, placed_at DESC)
    WHERE guest_phone IS NOT NULL;
