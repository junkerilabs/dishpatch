-- How many tills and kitchen screens a location may have paired at once (KAN-386). Only an operator
-- sets it. A location without a row has the standard limit from the configuration.
CREATE TABLE device_limits (
    id          uuid        NOT NULL,
    tenant_id   uuid        NOT NULL,
    location_id uuid        NOT NULL,
    max_devices integer     NOT NULL,
    created_at  timestamptz NOT NULL DEFAULT now(),
    updated_at  timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT pk_device_limits PRIMARY KEY (id),
    CONSTRAINT uq_device_limits_tenant_id_location_id UNIQUE (tenant_id, location_id),
    CONSTRAINT fk_device_limits_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE CASCADE,
    CONSTRAINT fk_device_limits_tenant_id_location_id FOREIGN KEY (tenant_id, location_id)
        REFERENCES locations (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT ck_device_limits_max_devices CHECK (max_devices BETWEEN 0 AND 200)
);

CREATE TRIGGER trg_device_limits_set_updated_at
    BEFORE UPDATE ON device_limits
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CALL isolate_tenant_rows('device_limits');
