-- A code a manager makes in the admin and types on a new till or kitchen screen, which pairs it
-- (KAN-386). The row goes when the code is used, so it works once; the nightly cleanup removes the
-- codes nobody typed. Only a hash is kept. A code is short, but it is useless after its few
-- minutes, so a fast hash is enough.
CREATE TABLE device_pairing_codes (
    id          uuid        NOT NULL,
    tenant_id   uuid        NOT NULL,
    location_id uuid        NOT NULL,
    name        text        NOT NULL,
    kind        text        NOT NULL,
    code_hash   text        NOT NULL,
    created_by  uuid        NOT NULL,
    expires_at  timestamptz NOT NULL,
    created_at  timestamptz NOT NULL DEFAULT now(),
    updated_at  timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT pk_device_pairing_codes PRIMARY KEY (id),
    CONSTRAINT uq_device_pairing_codes_tenant_id_id UNIQUE (tenant_id, id),
    CONSTRAINT uq_device_pairing_codes_tenant_id_code_hash UNIQUE (tenant_id, code_hash),
    CONSTRAINT fk_device_pairing_codes_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE CASCADE,
    CONSTRAINT fk_device_pairing_codes_tenant_id_location_id FOREIGN KEY (tenant_id, location_id)
        REFERENCES locations (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT fk_device_pairing_codes_tenant_id_created_by FOREIGN KEY (tenant_id, created_by)
        REFERENCES users (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT ck_device_pairing_codes_name CHECK (length(name) BETWEEN 1 AND 60),
    CONSTRAINT ck_device_pairing_codes_kind CHECK (kind IN ('TILL', 'KITCHEN')),
    CONSTRAINT ck_device_pairing_codes_code_hash CHECK (code_hash ~ '^[0-9a-f]{64}$')
);

CREATE TRIGGER trg_device_pairing_codes_set_updated_at
    BEFORE UPDATE ON device_pairing_codes
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

-- The foreign keys.
CREATE INDEX ix_device_pairing_codes_tenant_id_location_id
    ON device_pairing_codes (tenant_id, location_id);
CREATE INDEX ix_device_pairing_codes_tenant_id_created_by
    ON device_pairing_codes (tenant_id, created_by);

-- The nightly cleanup.
CREATE INDEX ix_device_pairing_codes_expires_at ON device_pairing_codes (expires_at);

CALL isolate_tenant_rows('device_pairing_codes');
