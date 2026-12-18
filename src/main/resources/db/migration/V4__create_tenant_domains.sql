-- Domains a customer storefront is served on. A request to one of these hosts names its tenant
-- without the X-Tenant header (ADR 0012). The table is read before the tenant is known, so it is
-- looked up by domain across all tenants.
CREATE TABLE tenant_domains (
    id         uuid        NOT NULL,
    tenant_id  uuid        NOT NULL,
    domain     text        NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT pk_tenant_domains PRIMARY KEY (id),
    CONSTRAINT fk_tenant_domains_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE CASCADE,
    -- One tenant per host name. Lower case only, so the unique constraint cannot be bypassed by
    -- changing the case.
    CONSTRAINT uq_tenant_domains_domain UNIQUE (domain),
    CONSTRAINT ck_tenant_domains_domain CHECK (
        length(domain) <= 253
        AND domain ~ '^([a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z]([a-z0-9-]{0,61}[a-z0-9])?$'
    )
);

CREATE TRIGGER trg_tenant_domains_set_updated_at
    BEFORE UPDATE ON tenant_domains
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE INDEX ix_tenant_domains_tenant_id ON tenant_domains (tenant_id);
