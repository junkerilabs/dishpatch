-- A location's own availability for a choice of a shared modifier group (KAN-89), such as a
-- topping one location has run out of. No row means the choice's own availability applies.
CREATE TABLE menu_modifier_choice_locations (
    id          uuid        NOT NULL,
    tenant_id   uuid        NOT NULL,
    choice_id   uuid        NOT NULL,
    location_id uuid        NOT NULL,
    available   boolean     NOT NULL,
    created_at  timestamptz NOT NULL DEFAULT now(),
    updated_at  timestamptz NOT NULL DEFAULT now(),
    version     bigint      NOT NULL DEFAULT 0,
    CONSTRAINT pk_menu_modifier_choice_locations PRIMARY KEY (id),
    CONSTRAINT fk_menu_modifier_choice_locations_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE RESTRICT,
    CONSTRAINT fk_menu_modifier_choice_locations_tenant_id_choice_id
        FOREIGN KEY (tenant_id, choice_id)
        REFERENCES menu_modifier_choices (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT fk_menu_modifier_choice_locations_tenant_id_location_id
        FOREIGN KEY (tenant_id, location_id)
        REFERENCES locations (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT uq_menu_modifier_choice_locations_tenant_id_choice_id_location_id
        UNIQUE (tenant_id, choice_id, location_id),
    CONSTRAINT ck_menu_modifier_choice_locations_version CHECK (version >= 0)
);

CREATE TRIGGER trg_menu_modifier_choice_locations_set_updated_at
    BEFORE UPDATE ON menu_modifier_choice_locations
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE INDEX ix_menu_modifier_choice_locations_tenant_id_location_id
    ON menu_modifier_choice_locations (tenant_id, location_id);
