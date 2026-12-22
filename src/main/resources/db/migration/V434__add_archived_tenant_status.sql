-- Platform tenant management (KAN-156): an archived tenant is closed for good but kept for its
-- records, and the operators' tenant list filters by status and sorts by name.
ALTER TABLE tenants DROP CONSTRAINT ck_tenants_status;

ALTER TABLE tenants
    ADD CONSTRAINT ck_tenants_status CHECK (status IN ('ACTIVE', 'SUSPENDED', 'ARCHIVED'));

CREATE INDEX ix_tenants_status_name ON tenants (status, name);
