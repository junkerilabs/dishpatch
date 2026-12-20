-- Menu revisions (KAN-87): a counter per tenant for the brand-wide menu and per location for its
-- own part, raised by every menu change. The public menu's ETag (KAN-86) is built from the brand
-- revision and the location's, so a change anywhere a location's menu reads from changes its ETag.
CREATE TABLE menu_revisions (
    id           uuid        NOT NULL,
    tenant_id    uuid        NOT NULL,
    location_id  uuid,
    location_key uuid        NOT NULL
        GENERATED ALWAYS AS (coalesce(location_id, '00000000-0000-0000-0000-000000000000')) STORED,
    revision     bigint      NOT NULL,
    created_at   timestamptz NOT NULL DEFAULT now(),
    updated_at   timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT pk_menu_revisions PRIMARY KEY (id),
    CONSTRAINT fk_menu_revisions_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE CASCADE,
    CONSTRAINT fk_menu_revisions_tenant_id_location_id FOREIGN KEY (tenant_id, location_id)
        REFERENCES locations (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT uq_menu_revisions_tenant_id_location_key UNIQUE (tenant_id, location_key),
    CONSTRAINT ck_menu_revisions_revision CHECK (revision >= 1)
);

CREATE TRIGGER trg_menu_revisions_set_updated_at
    BEFORE UPDATE ON menu_revisions
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE INDEX ix_menu_revisions_tenant_id_location_id ON menu_revisions (tenant_id, location_id);
