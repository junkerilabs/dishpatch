-- Custom scripts on a restaurant's website, such as an ad pixel, which only platform operators
-- keep (KAN-346). The current ones are a list on the design, like its HTML blocks.
ALTER TABLE site_designs
    ADD COLUMN scripts jsonb NOT NULL DEFAULT '[]'::jsonb;

-- Every script as it was saved, code included, with the operator's reason. The activity log's entry
-- points at the row, which stays when the script is changed or removed.
CREATE TABLE site_script_revisions (
    id         uuid        NOT NULL,
    tenant_id  uuid        NOT NULL,
    script     jsonb       NOT NULL,
    reason     text        NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT pk_site_script_revisions PRIMARY KEY (id),
    CONSTRAINT fk_site_script_revisions_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE RESTRICT,
    CONSTRAINT ck_site_script_revisions_script CHECK (jsonb_typeof(script) = 'object'),
    CONSTRAINT ck_site_script_revisions_reason CHECK (length(reason) BETWEEN 1 AND 300)
);

CREATE TRIGGER trg_site_script_revisions_set_updated_at
    BEFORE UPDATE ON site_script_revisions
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE INDEX ix_site_script_revisions_tenant_id ON site_script_revisions (tenant_id);

CALL isolate_tenant_rows('site_script_revisions');

-- Part of the activity log, which the application never deletes from (V545).
DO
$$
BEGIN
    EXECUTE format('REVOKE DELETE ON site_script_revisions FROM %I', '${runtime_role}');
END
$$;
