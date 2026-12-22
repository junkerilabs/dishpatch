-- Single-use OAuth states for connecting a restaurant's existing Stripe account (KAN-220). The
-- owner's browser carries the state value to Stripe and back; only its SHA-256 hash is stored, tied
-- to the location and the owner who asked, and it works once before it expires.
CREATE TABLE payment_connect_states (
    id          uuid        NOT NULL,
    tenant_id   uuid        NOT NULL,
    location_id uuid        NOT NULL,
    user_id     uuid        NOT NULL,
    token_hash  text        NOT NULL,
    expires_at  timestamptz NOT NULL,
    used_at     timestamptz,
    created_at  timestamptz NOT NULL DEFAULT now(),
    updated_at  timestamptz NOT NULL DEFAULT now(),
    version     bigint      NOT NULL DEFAULT 0,
    CONSTRAINT pk_payment_connect_states PRIMARY KEY (id),
    CONSTRAINT uq_payment_connect_states_token_hash UNIQUE (token_hash),
    CONSTRAINT fk_payment_connect_states_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE CASCADE,
    CONSTRAINT fk_payment_connect_states_tenant_id_location_id FOREIGN KEY (tenant_id, location_id)
        REFERENCES locations (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT fk_payment_connect_states_tenant_id_user_id FOREIGN KEY (tenant_id, user_id)
        REFERENCES users (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT ck_payment_connect_states_token_hash CHECK (length(token_hash) = 64),
    CONSTRAINT ck_payment_connect_states_version CHECK (version >= 0)
);

CREATE TRIGGER trg_payment_connect_states_set_updated_at
    BEFORE UPDATE ON payment_connect_states
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE INDEX ix_payment_connect_states_tenant_id_location_id
    ON payment_connect_states (tenant_id, location_id);
CREATE INDEX ix_payment_connect_states_tenant_id_user_id
    ON payment_connect_states (tenant_id, user_id);
