-- Bookings by party size (KAN-303). A booking holds seats from starts_at to ends_at; both are fixed
-- when it is made. Every booking locks its location's reservation_settings row before it counts the
-- guests already booked, so two at once cannot go over the guest limit.
CREATE TABLE reservations (
    id          uuid        NOT NULL,
    tenant_id   uuid        NOT NULL,
    location_id uuid        NOT NULL,
    -- The signed-in customer who booked; empty for a guest.
    customer_id uuid,
    status      text        NOT NULL,
    party_size  integer     NOT NULL,
    starts_at   timestamptz NOT NULL,
    ends_at     timestamptz NOT NULL,
    guest_name  text        NOT NULL,
    guest_email text        NOT NULL,
    guest_phone text        NOT NULL,
    note        text        NOT NULL DEFAULT '',
    created_at  timestamptz NOT NULL DEFAULT now(),
    updated_at  timestamptz NOT NULL DEFAULT now(),
    version     bigint      NOT NULL DEFAULT 0,
    CONSTRAINT pk_reservations PRIMARY KEY (id),
    CONSTRAINT fk_reservations_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE RESTRICT,
    CONSTRAINT fk_reservations_tenant_id_location_id FOREIGN KEY (tenant_id, location_id)
        REFERENCES locations (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_reservations_tenant_id_customer_id FOREIGN KEY (tenant_id, customer_id)
        REFERENCES users (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT uq_reservations_tenant_id_id UNIQUE (tenant_id, id),
    CONSTRAINT ck_reservations_status CHECK (status IN ('BOOKED', 'CANCELLED')),
    CONSTRAINT ck_reservations_party_size CHECK (party_size >= 1),
    CONSTRAINT ck_reservations_times CHECK (ends_at > starts_at),
    CONSTRAINT ck_reservations_guest_name CHECK (length(btrim(guest_name)) BETWEEN 1 AND 100),
    CONSTRAINT ck_reservations_guest_email CHECK (
        guest_email = lower(btrim(guest_email)) AND length(guest_email) BETWEEN 3 AND 254
    ),
    CONSTRAINT ck_reservations_guest_phone CHECK (guest_phone ~ '^\+[1-9][0-9]{1,14}$'),
    CONSTRAINT ck_reservations_note CHECK (length(note) <= 500)
);

CREATE TRIGGER trg_reservations_set_updated_at
    BEFORE UPDATE ON reservations
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

-- A location's bookings around a time, for the guests present at once; also serves the foreign key.
CREATE INDEX ix_reservations_tenant_id_location_id_starts_at
    ON reservations (tenant_id, location_id, starts_at);
CREATE INDEX ix_reservations_tenant_id_customer_id ON reservations (tenant_id, customer_id);

-- The private links that open a booking, one per email. Only the token's hash is kept.
CREATE TABLE reservation_links (
    id             uuid        NOT NULL,
    tenant_id      uuid        NOT NULL,
    reservation_id uuid        NOT NULL,
    token_hash     text        NOT NULL,
    created_at     timestamptz NOT NULL DEFAULT now(),
    updated_at     timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT pk_reservation_links PRIMARY KEY (id),
    CONSTRAINT fk_reservation_links_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE RESTRICT,
    CONSTRAINT fk_reservation_links_tenant_id_reservation_id FOREIGN KEY (tenant_id, reservation_id)
        REFERENCES reservations (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT uq_reservation_links_tenant_id_token_hash UNIQUE (tenant_id, token_hash),
    CONSTRAINT ck_reservation_links_token_hash CHECK (token_hash ~ '^[0-9a-f]{64}$')
);

CREATE INDEX ix_reservation_links_tenant_id_reservation_id
    ON reservation_links (tenant_id, reservation_id);

CREATE TRIGGER trg_reservation_links_set_updated_at
    BEFORE UPDATE ON reservation_links
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

ALTER TABLE idempotency_keys
    DROP CONSTRAINT ck_idempotency_keys_operation,
    ADD CONSTRAINT ck_idempotency_keys_operation CHECK (
        operation IN ('CREATE_ORDER', 'CREATE_PAYMENT', 'REFUND_ORDER', 'CREATE_RESERVATION')
    );
