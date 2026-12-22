-- Categories platform operators maintain to classify locations, such as "Pizza" or "Vegan"
-- (KAN-160). Global, not tenant-owned. Archived categories stay so assignments keep their meaning,
-- but they are left out of the public list and cannot be assigned again.
CREATE TABLE location_categories (
    id          uuid        NOT NULL,
    name        text        NOT NULL,
    position    integer     NOT NULL DEFAULT 0,
    archived_at timestamptz,
    created_at  timestamptz NOT NULL DEFAULT now(),
    updated_at  timestamptz NOT NULL DEFAULT now(),
    version     bigint      NOT NULL DEFAULT 0,
    CONSTRAINT pk_location_categories PRIMARY KEY (id),
    CONSTRAINT ck_location_categories_name CHECK (length(btrim(name)) BETWEEN 1 AND 60),
    CONSTRAINT ck_location_categories_position CHECK (position >= 0),
    CONSTRAINT ck_location_categories_version CHECK (version >= 0)
);

CREATE TRIGGER trg_location_categories_set_updated_at
    BEFORE UPDATE ON location_categories
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

-- Names are unique whatever their case, archived ones included.
CREATE UNIQUE INDEX uq_location_categories_name ON location_categories (lower(name));

-- Which categories a location is in.
CREATE TABLE location_category_assignments (
    id          uuid        NOT NULL,
    tenant_id   uuid        NOT NULL,
    location_id uuid        NOT NULL,
    category_id uuid        NOT NULL,
    created_at  timestamptz NOT NULL DEFAULT now(),
    updated_at  timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT pk_location_category_assignments PRIMARY KEY (id),
    CONSTRAINT fk_location_category_assignments_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE RESTRICT,
    CONSTRAINT fk_location_category_assignments_tenant_id_location_id
        FOREIGN KEY (tenant_id, location_id) REFERENCES locations (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT fk_location_category_assignments_category_id FOREIGN KEY (category_id)
        REFERENCES location_categories (id) ON DELETE RESTRICT,
    CONSTRAINT uq_location_category_assignments_location_category
        UNIQUE (tenant_id, location_id, category_id)
);

CREATE TRIGGER trg_location_category_assignments_set_updated_at
    BEFORE UPDATE ON location_category_assignments
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE INDEX ix_location_category_assignments_category_id
    ON location_category_assignments (category_id);
