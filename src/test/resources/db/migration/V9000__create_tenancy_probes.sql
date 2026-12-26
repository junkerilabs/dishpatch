-- Test-only table, never shipped: tests prove tenant isolation on it before any real tenant-owned
-- entity exists. The version is far above the production range so it never collides with one.
CREATE TABLE tenancy_probes (
    id         uuid        NOT NULL,
    tenant_id  uuid        NOT NULL,
    name       text        NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT pk_tenancy_probes PRIMARY KEY (id),
    CONSTRAINT fk_tenancy_probes_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE CASCADE
);

CREATE TRIGGER trg_tenancy_probes_set_updated_at
    BEFORE UPDATE ON tenancy_probes
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE INDEX ix_tenancy_probes_tenant_id ON tenancy_probes (tenant_id);

CALL isolate_tenant_rows('tenancy_probes');
