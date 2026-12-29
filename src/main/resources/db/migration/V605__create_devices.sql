-- A till or a kitchen screen paired to one location (KAN-362). It signs in with its own credential,
-- of which only the hash is kept, so it stays on until someone unpairs it. An unpaired device keeps
-- its row, because orders and the audit log name it.
CREATE TABLE devices (
    id              uuid        NOT NULL,
    tenant_id       uuid        NOT NULL,
    location_id     uuid        NOT NULL,
    name            text        NOT NULL,
    kind            text        NOT NULL,
    credential_hash text        NOT NULL,
    paired_by       uuid        NOT NULL,
    last_seen_at    timestamptz,
    unpaired_at     timestamptz,
    created_at      timestamptz NOT NULL DEFAULT now(),
    updated_at      timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT pk_devices PRIMARY KEY (id),
    CONSTRAINT uq_devices_tenant_id_id UNIQUE (tenant_id, id),
    CONSTRAINT uq_devices_tenant_id_credential_hash UNIQUE (tenant_id, credential_hash),
    CONSTRAINT fk_devices_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE CASCADE,
    CONSTRAINT fk_devices_tenant_id_location_id FOREIGN KEY (tenant_id, location_id)
        REFERENCES locations (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT fk_devices_tenant_id_paired_by FOREIGN KEY (tenant_id, paired_by)
        REFERENCES users (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT ck_devices_name CHECK (length(name) BETWEEN 1 AND 60),
    CONSTRAINT ck_devices_kind CHECK (kind IN ('TILL', 'KITCHEN')),
    CONSTRAINT ck_devices_credential_hash CHECK (credential_hash ~ '^[0-9a-f]{64}$')
);

CREATE TRIGGER trg_devices_set_updated_at
    BEFORE UPDATE ON devices
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

-- A location's devices by name, and the foreign key to locations.
CREATE INDEX ix_devices_tenant_id_location_id_name ON devices (tenant_id, location_id, name);

-- The foreign key to users.
CREATE INDEX ix_devices_tenant_id_paired_by ON devices (tenant_id, paired_by);

CALL isolate_tenant_rows('devices');

-- What a device does, or is refused, goes to the audit log under its own name.
ALTER TABLE audit_events
    DROP CONSTRAINT ck_audit_events_actor_type,
    ADD CONSTRAINT ck_audit_events_actor_type
        CHECK (actor_type IN ('USER', 'OPERATOR', 'SYSTEM', 'DEVICE')) NOT VALID;
