-- Messages to phones (KAN-371, KAN-414). A phone is named by the token its push service gave the
-- app on it. It belongs to the person who signed in there, or, for a guest, to one order.
CREATE TABLE push_phones (
    id         uuid        NOT NULL,
    tenant_id  uuid        NOT NULL,
    -- CUSTOMER is the restaurant's own app and STAFF the one its team uses. One person may use
    -- both, and each gets only its own messages.
    app        text        NOT NULL,
    push_token text        NOT NULL,
    user_id    uuid,
    order_id   uuid,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT pk_push_phones PRIMARY KEY (id),
    CONSTRAINT fk_push_phones_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE CASCADE,
    CONSTRAINT fk_push_phones_tenant_id_user_id FOREIGN KEY (tenant_id, user_id)
        REFERENCES users (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT fk_push_phones_tenant_id_order_id FOREIGN KEY (tenant_id, order_id)
        REFERENCES orders (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT ck_push_phones_app CHECK (app IN ('CUSTOMER', 'STAFF')),
    CONSTRAINT ck_push_phones_push_token CHECK (length(push_token) BETWEEN 1 AND 300),
    CONSTRAINT ck_push_phones_owner CHECK (
        num_nonnulls(user_id, order_id) = 1 AND (order_id IS NULL OR app = 'CUSTOMER')
    )
);

-- A phone is one signed-in person's at a time, and a guest's once for each order.
CREATE UNIQUE INDEX uq_push_phones_tenant_id_push_token
    ON push_phones (tenant_id, push_token) WHERE user_id IS NOT NULL;
CREATE UNIQUE INDEX uq_push_phones_tenant_id_order_id_push_token
    ON push_phones (tenant_id, order_id, push_token);
CREATE INDEX ix_push_phones_tenant_id_user_id ON push_phones (tenant_id, user_id);

CREATE TRIGGER trg_push_phones_set_updated_at
    BEFORE UPDATE ON push_phones
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

-- What each person on the team wants to hear about, and where. No row means no messages.
CREATE TABLE push_choices (
    id          uuid        NOT NULL,
    tenant_id   uuid        NOT NULL,
    user_id     uuid        NOT NULL,
    location_id uuid        NOT NULL,
    event       text        NOT NULL,
    created_at  timestamptz NOT NULL DEFAULT now(),
    updated_at  timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT pk_push_choices PRIMARY KEY (id),
    CONSTRAINT fk_push_choices_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE CASCADE,
    CONSTRAINT fk_push_choices_tenant_id_user_id FOREIGN KEY (tenant_id, user_id)
        REFERENCES users (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT fk_push_choices_tenant_id_location_id FOREIGN KEY (tenant_id, location_id)
        REFERENCES locations (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT ck_push_choices_event CHECK (event IN (
        'NEW_ORDER', 'CANCELLED_ORDER', 'PRINT_FAILED', 'PRINTER_OFFLINE', 'NEW_RESERVATION',
        'CARD_DISPUTE'
    )),
    CONSTRAINT uq_push_choices_tenant_id_user_id_location_id_event
        UNIQUE (tenant_id, user_id, location_id, event)
);

CREATE INDEX ix_push_choices_tenant_id_location_id_event
    ON push_choices (tenant_id, location_id, event);

CREATE TRIGGER trg_push_choices_set_updated_at
    BEFORE UPDATE ON push_choices
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

-- When a person's phones stay quiet, on their own clock. It may run past midnight.
CREATE TABLE push_quiet_hours (
    id         uuid        NOT NULL,
    tenant_id  uuid        NOT NULL,
    user_id    uuid        NOT NULL,
    starts_at  time        NOT NULL,
    ends_at    time        NOT NULL,
    time_zone  text        NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT pk_push_quiet_hours PRIMARY KEY (id),
    CONSTRAINT fk_push_quiet_hours_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE CASCADE,
    CONSTRAINT fk_push_quiet_hours_tenant_id_user_id FOREIGN KEY (tenant_id, user_id)
        REFERENCES users (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT ck_push_quiet_hours_times CHECK (starts_at <> ends_at),
    CONSTRAINT ck_push_quiet_hours_time_zone CHECK (length(time_zone) BETWEEN 1 AND 64),
    CONSTRAINT uq_push_quiet_hours_tenant_id_user_id UNIQUE (tenant_id, user_id)
);

CREATE TRIGGER trg_push_quiet_hours_set_updated_at
    BEFORE UPDATE ON push_quiet_hours
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CALL isolate_tenant_rows('push_phones');
CALL isolate_tenant_rows('push_choices');
CALL isolate_tenant_rows('push_quiet_hours');
