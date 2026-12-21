-- The locations where the loyalty program runs (KAN-126). A program with no rows runs at every
-- location, so a new location joins it by default.

-- A child row points at its settings by (tenant_id, id), so the pair needs its own unique key.
ALTER TABLE loyalty_settings
    ADD CONSTRAINT uq_loyalty_settings_tenant_id_id UNIQUE (tenant_id, id);

CREATE TABLE loyalty_settings_locations (
    id          uuid        NOT NULL,
    tenant_id   uuid        NOT NULL,
    settings_id uuid        NOT NULL,
    location_id uuid        NOT NULL,
    created_at  timestamptz NOT NULL DEFAULT now(),
    updated_at  timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT pk_loyalty_settings_locations PRIMARY KEY (id),
    CONSTRAINT fk_loyalty_settings_locations_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE RESTRICT,
    CONSTRAINT fk_loyalty_settings_locations_tenant_id_settings_id
        FOREIGN KEY (tenant_id, settings_id)
        REFERENCES loyalty_settings (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT fk_loyalty_settings_locations_tenant_id_location_id
        FOREIGN KEY (tenant_id, location_id)
        REFERENCES locations (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT uq_loyalty_settings_locations_tenant_id_settings_id_location_id
        UNIQUE (tenant_id, settings_id, location_id)
);

CREATE TRIGGER trg_loyalty_settings_locations_set_updated_at
    BEFORE UPDATE ON loyalty_settings_locations
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE INDEX ix_loyalty_settings_locations_tenant_id_location_id
    ON loyalty_settings_locations (tenant_id, location_id);
