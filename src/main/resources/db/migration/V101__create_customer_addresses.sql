-- Saved delivery addresses of customers (KAN-72). The point is filled in when the address is
-- geocoded for a delivery check (KAN-147, KAN-79).
CREATE TABLE customer_addresses (
    id           uuid                  NOT NULL,
    tenant_id    uuid                  NOT NULL,
    user_id      uuid                  NOT NULL,
    label        text,
    line1        text                  NOT NULL,
    line2        text,
    city         text                  NOT NULL,
    region       text                  NOT NULL,
    postal_code  text                  NOT NULL,
    country_code text                  NOT NULL,
    instructions text,
    is_default   boolean               NOT NULL DEFAULT false,
    point        geometry(Point, 4326),
    created_at   timestamptz           NOT NULL DEFAULT now(),
    updated_at   timestamptz           NOT NULL DEFAULT now(),
    version      bigint                NOT NULL DEFAULT 0,
    CONSTRAINT pk_customer_addresses PRIMARY KEY (id),
    CONSTRAINT fk_customer_addresses_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE RESTRICT,
    -- An address is the customer's own data and goes with the account.
    CONSTRAINT fk_customer_addresses_tenant_id_user_id FOREIGN KEY (tenant_id, user_id)
        REFERENCES users (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT ck_customer_addresses_label CHECK (length(label) <= 50),
    CONSTRAINT ck_customer_addresses_line1 CHECK (length(btrim(line1)) BETWEEN 1 AND 200),
    CONSTRAINT ck_customer_addresses_line2 CHECK (length(line2) <= 200),
    CONSTRAINT ck_customer_addresses_city CHECK (length(btrim(city)) BETWEEN 1 AND 100),
    CONSTRAINT ck_customer_addresses_region CHECK (length(btrim(region)) BETWEEN 1 AND 100),
    CONSTRAINT ck_customer_addresses_postal_code CHECK (length(btrim(postal_code)) BETWEEN 1 AND 20),
    CONSTRAINT ck_customer_addresses_country_code CHECK (country_code ~ '^[A-Z]{2}$'),
    CONSTRAINT ck_customer_addresses_instructions CHECK (length(instructions) <= 500),
    CONSTRAINT ck_customer_addresses_version CHECK (version >= 0)
);

CREATE TRIGGER trg_customer_addresses_set_updated_at
    BEFORE UPDATE ON customer_addresses
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

-- A customer's addresses, newest first; also serves the foreign key.
CREATE INDEX ix_customer_addresses_tenant_id_user_id_created_at
    ON customer_addresses (tenant_id, user_id, created_at DESC);
-- At most one default address per customer.
CREATE UNIQUE INDEX uq_customer_addresses_tenant_id_user_id_default
    ON customer_addresses (tenant_id, user_id) WHERE is_default;
