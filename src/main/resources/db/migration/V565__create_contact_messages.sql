-- What guests write to a location from its contact page (KAN-314). Rows are deleted after
-- dishpatch.contact-messages.retention, because the page promises that a guest's details are used
-- only to reply.
CREATE TABLE contact_messages (
    id          uuid        NOT NULL,
    tenant_id   uuid        NOT NULL,
    location_id uuid        NOT NULL,
    subject     text        NOT NULL,
    message     text        NOT NULL,
    guest_name  text        NOT NULL,
    guest_email text        NOT NULL,
    guest_phone text,
    received_at timestamptz NOT NULL,
    created_at  timestamptz NOT NULL DEFAULT now(),
    updated_at  timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT pk_contact_messages PRIMARY KEY (id),
    CONSTRAINT fk_contact_messages_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE RESTRICT,
    CONSTRAINT fk_contact_messages_tenant_id_location_id FOREIGN KEY (tenant_id, location_id)
        REFERENCES locations (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT ck_contact_messages_subject
        CHECK (subject IN ('QUESTION', 'ORDER_PROBLEM', 'FEEDBACK', 'OTHER')),
    CONSTRAINT ck_contact_messages_message CHECK (length(message) BETWEEN 1 AND 2000),
    CONSTRAINT ck_contact_messages_guest_name CHECK (length(btrim(guest_name)) BETWEEN 1 AND 100),
    CONSTRAINT ck_contact_messages_guest_email CHECK (
        guest_email = lower(btrim(guest_email)) AND length(guest_email) BETWEEN 3 AND 254
    ),
    CONSTRAINT ck_contact_messages_guest_phone CHECK (length(guest_phone) BETWEEN 3 AND 16)
);

CREATE TRIGGER trg_contact_messages_set_updated_at
    BEFORE UPDATE ON contact_messages
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

-- A location's messages, newest first; also serves the foreign key.
CREATE INDEX ix_contact_messages_tenant_id_location_id_received_at
    ON contact_messages (tenant_id, location_id, received_at);

-- Every restaurant's old messages, for the nightly delete.
CREATE INDEX ix_contact_messages_received_at ON contact_messages (received_at);
