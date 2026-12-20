-- Third-party integrations (KAN-144): each location's settings for a provider, and every webhook
-- received from or call made to a provider. The providers themselves are a fixed list known to the
-- code (Stripe for go-live), so they are a CHECK rather than a table: adding one needs code anyway.

-- One row per location and provider. Non-secret settings, such as a publishable key, are a JSON
-- object the application validates per provider. Secrets are a JSON object of Tink ciphertexts
-- (KAN-143), one per field, each encrypted with the location and field as associated data, so a
-- value copied to another location or field does not decrypt.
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
    CONSTRAINT ck_location_integrations_provider CHECK (provider IN ('STRIPE')),
    CONSTRAINT ck_location_integrations_settings CHECK (jsonb_typeof(settings) = 'object'),
    CONSTRAINT ck_location_integrations_secrets CHECK (jsonb_typeof(secrets) = 'object')
);

CREATE TRIGGER trg_location_integrations_set_updated_at
    BEFORE UPDATE ON location_integrations
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

-- One row per webhook received or call made. A received event keeps the provider's event id, and
-- the unique constraint makes a redelivered webhook a duplicate insert, which is how it is
-- recognized as already seen. Provider event ids are unique across all of a provider's accounts,
-- so the constraint is not scoped to the tenant.
CREATE TABLE integration_events (
    id                uuid        NOT NULL,
    tenant_id         uuid        NOT NULL,
    location_id       uuid        NOT NULL,
    provider          text        NOT NULL,
    direction         text        NOT NULL,
    external_event_id text,
    event_type        text        NOT NULL,
    status            text        NOT NULL,
    payload           jsonb       NOT NULL,
    error             text,
    attempts          integer     NOT NULL DEFAULT 0,
    processed_at      timestamptz,
    version           bigint      NOT NULL DEFAULT 0,
    created_at        timestamptz NOT NULL DEFAULT now(),
    updated_at        timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT pk_integration_events PRIMARY KEY (id),
    CONSTRAINT fk_integration_events_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE CASCADE,
    CONSTRAINT fk_integration_events_tenant_id_location_id FOREIGN KEY (tenant_id, location_id)
        REFERENCES locations (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT uq_integration_events_provider_external_event_id
        UNIQUE (provider, external_event_id),
    CONSTRAINT ck_integration_events_provider CHECK (provider IN ('STRIPE')),
    CONSTRAINT ck_integration_events_direction CHECK (direction IN ('INBOUND', 'OUTBOUND')),
    -- Every received webhook carries the provider's id; calls made have none.
    CONSTRAINT ck_integration_events_external_event_id CHECK (
        (direction = 'INBOUND') = (external_event_id IS NOT NULL)
        AND length(external_event_id) BETWEEN 1 AND 255),
    CONSTRAINT ck_integration_events_event_type CHECK (length(event_type) BETWEEN 1 AND 255),
    CONSTRAINT ck_integration_events_status
        CHECK (status IN ('RECEIVED', 'PROCESSED', 'IGNORED', 'FAILED')),
    CONSTRAINT ck_integration_events_payload CHECK (jsonb_typeof(payload) = 'object'),
    CONSTRAINT ck_integration_events_error CHECK (length(error) BETWEEN 1 AND 2000),
    CONSTRAINT ck_integration_events_attempts CHECK (attempts >= 0),
    -- A finished event says when it finished; one still waiting does not.
    CONSTRAINT ck_integration_events_processed_at
        CHECK ((status = 'RECEIVED') = (processed_at IS NULL))
);

CREATE TRIGGER trg_integration_events_set_updated_at
    BEFORE UPDATE ON integration_events
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

-- A location's events, newest first, and the foreign key to locations.
CREATE INDEX ix_integration_events_tenant_id_location_id_created_at
    ON integration_events (tenant_id, location_id, created_at);

-- The worker's queue of events still to process.
CREATE INDEX ix_integration_events_status_created_at
    ON integration_events (status, created_at) WHERE status = 'RECEIVED';
