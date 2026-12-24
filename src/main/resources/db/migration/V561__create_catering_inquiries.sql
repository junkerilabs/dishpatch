-- Requests for events too large or too custom to order online (KAN-300). Each location turns them
-- on for itself; they are off everywhere to start with.
ALTER TABLE locations ADD COLUMN catering_inquiries boolean NOT NULL DEFAULT false;

CREATE TABLE catering_inquiries (
    id          uuid        NOT NULL,
    tenant_id   uuid        NOT NULL,
    location_id uuid        NOT NULL,
    status      text        NOT NULL,
    guest_name  text        NOT NULL,
    guest_email text        NOT NULL,
    guest_phone text        NOT NULL,
    event_at    timestamptz NOT NULL,
    guests      integer     NOT NULL,
    handover    text        NOT NULL,
    message     text        NOT NULL,
    received_at timestamptz NOT NULL,
    created_at  timestamptz NOT NULL DEFAULT now(),
    updated_at  timestamptz NOT NULL DEFAULT now(),
    version     bigint      NOT NULL DEFAULT 0,
    CONSTRAINT pk_catering_inquiries PRIMARY KEY (id),
    CONSTRAINT fk_catering_inquiries_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE RESTRICT,
    CONSTRAINT fk_catering_inquiries_tenant_id_location_id FOREIGN KEY (tenant_id, location_id)
        REFERENCES locations (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT ck_catering_inquiries_status CHECK (status IN ('NEW', 'CONTACTED', 'WON', 'LOST')),
    CONSTRAINT ck_catering_inquiries_guest_name CHECK (length(btrim(guest_name)) BETWEEN 1 AND 100),
    CONSTRAINT ck_catering_inquiries_guest_email CHECK (
        guest_email = lower(btrim(guest_email)) AND length(guest_email) BETWEEN 3 AND 254
    ),
    CONSTRAINT ck_catering_inquiries_guest_phone CHECK (guest_phone ~ '^\+[1-9][0-9]{1,14}$'),
    CONSTRAINT ck_catering_inquiries_guests CHECK (guests BETWEEN 1 AND 100000),
    CONSTRAINT ck_catering_inquiries_handover CHECK (handover IN ('PICKUP', 'DELIVERY')),
    CONSTRAINT ck_catering_inquiries_message CHECK (length(message) BETWEEN 1 AND 2000)
);

CREATE TRIGGER trg_catering_inquiries_set_updated_at
    BEFORE UPDATE ON catering_inquiries
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

-- A location's inquiries, newest first; also serves the foreign key.
CREATE INDEX ix_catering_inquiries_tenant_id_location_id_received_at
    ON catering_inquiries (tenant_id, location_id, received_at);
