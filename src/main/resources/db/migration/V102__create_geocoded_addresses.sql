-- Stored Google geocoding results (KAN-147), so a repeat lookup of the same address makes no
-- external call. Google's terms let coordinates be kept for up to 30 days, so every row records
-- when it was looked up and the nightly cleanup deletes rows older than that. A null point means
-- Google found nothing, which is stored too, so a bad address is not looked up again and again.
CREATE TABLE geocoded_addresses (
    id                 uuid                  NOT NULL,
    tenant_id          uuid                  NOT NULL,
    normalized_address text                  NOT NULL,
    point              geometry(Point, 4326),
    geocoded_at        timestamptz           NOT NULL,
    created_at         timestamptz           NOT NULL DEFAULT now(),
    updated_at         timestamptz           NOT NULL DEFAULT now(),
    version            bigint                NOT NULL DEFAULT 0,
    CONSTRAINT pk_geocoded_addresses PRIMARY KEY (id),
    CONSTRAINT fk_geocoded_addresses_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE RESTRICT,
    CONSTRAINT uq_geocoded_addresses_tenant_id_normalized_address
        UNIQUE (tenant_id, normalized_address),
    CONSTRAINT ck_geocoded_addresses_normalized_address
        CHECK (length(normalized_address) BETWEEN 1 AND 500),
    CONSTRAINT ck_geocoded_addresses_version CHECK (version >= 0)
);

CREATE TRIGGER trg_geocoded_addresses_set_updated_at
    BEFORE UPDATE ON geocoded_addresses
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

-- The nightly cleanup finds expired rows across tenants.
CREATE INDEX ix_geocoded_addresses_geocoded_at ON geocoded_addresses (geocoded_at);
