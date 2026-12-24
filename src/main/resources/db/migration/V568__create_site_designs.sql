-- Each restaurant's website design (KAN-311): the look a platform operator picks, which is live at
-- once, and the home page content the owner edits as a draft and then publishes.
--
-- A restaurant gets its row with its first change. Until then the application answers with the
-- default design, so every site opens. The names of themes and layouts are listed once, in the
-- application's enums (published in OpenAPI), so a new theme needs no migration.
CREATE TABLE site_designs (
    id                  uuid        NOT NULL,
    tenant_id           uuid        NOT NULL,
    theme               varchar(30) NOT NULL,
    header              varchar(30) NOT NULL,
    top                 varchar(30) NOT NULL,
    footer              varchar(30) NOT NULL,
    draft               jsonb       NOT NULL,
    published           jsonb       NOT NULL,
    published_at        timestamptz,
    -- The last change of any kind. The id is a member of staff's or an operator's, so it has no
    -- foreign key; changed_by_operator says which.
    changed_at          timestamptz NOT NULL,
    changed_by          uuid        NOT NULL,
    changed_by_operator boolean     NOT NULL,
    created_at          timestamptz NOT NULL DEFAULT now(),
    updated_at          timestamptz NOT NULL DEFAULT now(),
    version             bigint      NOT NULL DEFAULT 0,
    CONSTRAINT pk_site_designs PRIMARY KEY (id),
    CONSTRAINT fk_site_designs_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE RESTRICT,
    CONSTRAINT uq_site_designs_tenant_id UNIQUE (tenant_id),
    CONSTRAINT ck_site_designs_draft CHECK (jsonb_typeof(draft) = 'object'),
    CONSTRAINT ck_site_designs_published CHECK (jsonb_typeof(published) = 'object'),
    CONSTRAINT ck_site_designs_version CHECK (version >= 0)
);

CREATE TRIGGER trg_site_designs_set_updated_at
    BEFORE UPDATE ON site_designs
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();
