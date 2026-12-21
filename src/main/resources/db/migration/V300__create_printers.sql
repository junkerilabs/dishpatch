-- Printers (KAN-139): the HSPOS cloud printers at each location and what their last message said.
-- A printer's online status is derived from last_seen_at and the configured threshold, so no job
-- marks printers offline.

CREATE TABLE printers (
    id           uuid        NOT NULL,
    tenant_id    uuid        NOT NULL,
    location_id  uuid        NOT NULL,
    -- The CPU id on the printer's self-test page; its command topic is "Prn" followed by it. A
    -- printer's messages name only the printer, so the id is unique across tenants.
    cpu_id       text        NOT NULL,
    name         text        NOT NULL,
    role         text        NOT NULL,
    -- Set from every message the printer sends. updated_at moves with these updates too.
    last_seen_at timestamptz,
    -- The printer's 16-bit status from its last message, as 4 hex digits.
    last_state   text,
    -- The printer said it went offline; its next message clears this.
    signed_off   boolean     NOT NULL DEFAULT false,
    created_at   timestamptz NOT NULL DEFAULT now(),
    updated_at   timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT pk_printers PRIMARY KEY (id),
    CONSTRAINT fk_printers_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE RESTRICT,
    CONSTRAINT fk_printers_tenant_id_location_id FOREIGN KEY (tenant_id, location_id)
        REFERENCES locations (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT uq_printers_cpu_id UNIQUE (cpu_id),
    CONSTRAINT ck_printers_cpu_id CHECK (cpu_id ~ '^[A-Za-z0-9_-]{1,64}$'),
    CONSTRAINT ck_printers_name CHECK (length(btrim(name)) BETWEEN 1 AND 100),
    CONSTRAINT ck_printers_role CHECK (role IN ('KITCHEN', 'RECEIPT')),
    CONSTRAINT ck_printers_last_state CHECK (last_state ~ '^[0-9A-Fa-f]{4}$')
);
CREATE INDEX ix_printers_tenant_id_location_id ON printers (tenant_id, location_id);
CREATE TRIGGER trg_printers_set_updated_at
    BEFORE UPDATE ON printers
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();
