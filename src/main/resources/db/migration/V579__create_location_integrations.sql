-- Each location's own account with a provider it connects itself, such as DoorDash Drive (KAN-145).
-- Stripe is not one of them: it is reached through the platform's own keys (ADR 0019), which is why
-- the first table of this name went away in V491.

-- One row per location and provider. Settings that are not secret are a JSON object the application
-- checks per provider. Secrets are a JSON object of Tink ciphertexts (KAN-143), one per field, each
-- encrypted with the tenant, location, provider and field as associated data, so a value copied to
-- another place does not decrypt. Disconnecting deletes the row.
CREATE TABLE location_integrations (
    id          uuid        NOT NULL,
    tenant_id   uuid        NOT NULL,
    location_id uuid        NOT NULL,
    provider    text        NOT NULL,
    enabled     boolean     NOT NULL DEFAULT false,
    settings    jsonb       NOT NULL DEFAULT '{}',
    secrets     jsonb       NOT NULL DEFAULT '{}',
    version     bigint      NOT NULL DEFAULT 0,
    created_at  timestamptz NOT NULL DEFAULT now(),
    updated_at  timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT pk_location_integrations PRIMARY KEY (id),
    CONSTRAINT fk_location_integrations_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE CASCADE,
    CONSTRAINT fk_location_integrations_tenant_id_location_id FOREIGN KEY (tenant_id, location_id)
        REFERENCES locations (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT uq_location_integrations_tenant_id_location_id_provider
        UNIQUE (tenant_id, location_id, provider),
    CONSTRAINT ck_location_integrations_provider CHECK (provider IN ('DOORDASH')),
    CONSTRAINT ck_location_integrations_settings CHECK (jsonb_typeof(settings) = 'object'),
    CONSTRAINT ck_location_integrations_secrets CHECK (jsonb_typeof(secrets) = 'object')
);

CREATE TRIGGER trg_location_integrations_set_updated_at
    BEFORE UPDATE ON location_integrations
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();
