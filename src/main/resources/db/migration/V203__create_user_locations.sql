-- The locations a staff member or manager works at (KAN-77). Owners act at every location and get
-- no rows. Read on each request, so a change applies at once, not at the next sign-in (BR-007).
CREATE TABLE user_locations (
    id          uuid        NOT NULL,
    tenant_id   uuid        NOT NULL,
    user_id     uuid        NOT NULL,
    location_id uuid        NOT NULL,
    created_at  timestamptz NOT NULL DEFAULT now(),
    updated_at  timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT pk_user_locations PRIMARY KEY (id),
    CONSTRAINT fk_user_locations_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE CASCADE,
    CONSTRAINT fk_user_locations_tenant_id_user_id FOREIGN KEY (tenant_id, user_id)
        REFERENCES users (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT fk_user_locations_tenant_id_location_id FOREIGN KEY (tenant_id, location_id)
        REFERENCES locations (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT uq_user_locations_tenant_id_user_id_location_id
        UNIQUE (tenant_id, user_id, location_id)
);

CREATE TRIGGER trg_user_locations_set_updated_at
    BEFORE UPDATE ON user_locations
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

-- A location's managers, and the foreign key to locations.
CREATE INDEX ix_user_locations_tenant_id_location_id ON user_locations (tenant_id, location_id);
