-- An optional second sign-in step for restaurant staff (KAN-182): an authenticator app code (TOTP,
-- RFC 6238), with one-time recovery codes for a lost device.

-- One authenticator per person. The shared secret is encrypted by the application and never stored
-- in the clear. A row without confirmed_at is one the person started but has not yet proved.
CREATE TABLE user_authenticators (
    id                uuid        NOT NULL,
    tenant_id         uuid        NOT NULL,
    user_id           uuid        NOT NULL,
    secret_ciphertext text        NOT NULL,
    started_at        timestamptz NOT NULL,
    confirmed_at      timestamptz,
    -- The newest 30-second step whose code was accepted, so a code seen once cannot be used again.
    last_used_step    bigint,
    created_at        timestamptz NOT NULL DEFAULT now(),
    updated_at        timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT pk_user_authenticators PRIMARY KEY (id),
    CONSTRAINT fk_user_authenticators_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE RESTRICT,
    CONSTRAINT fk_user_authenticators_tenant_id_user_id FOREIGN KEY (tenant_id, user_id)
        REFERENCES users (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT uq_user_authenticators_tenant_id_user_id UNIQUE (tenant_id, user_id),
    CONSTRAINT ck_user_authenticators_secret_ciphertext CHECK (
        length(secret_ciphertext) BETWEEN 1 AND 1000
    ),
    CONSTRAINT ck_user_authenticators_last_used_step CHECK (last_used_step >= 0)
);

CREATE TRIGGER trg_user_authenticators_set_updated_at
    BEFORE UPDATE ON user_authenticators
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

-- Unused recovery codes, hashed with the password encoder. A code is deleted when it is used.
CREATE TABLE user_recovery_codes (
    id         uuid        NOT NULL,
    tenant_id  uuid        NOT NULL,
    user_id    uuid        NOT NULL,
    code_hash  text        NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT pk_user_recovery_codes PRIMARY KEY (id),
    CONSTRAINT fk_user_recovery_codes_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE RESTRICT,
    CONSTRAINT fk_user_recovery_codes_tenant_id_user_id FOREIGN KEY (tenant_id, user_id)
        REFERENCES users (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT ck_user_recovery_codes_code_hash CHECK (length(code_hash) BETWEEN 1 AND 500)
);

CREATE TRIGGER trg_user_recovery_codes_set_updated_at
    BEFORE UPDATE ON user_recovery_codes
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE INDEX ix_user_recovery_codes_tenant_id_user_id ON user_recovery_codes (tenant_id, user_id);

-- A restaurant's sign-in rules for its staff. No row means the second step is optional.
CREATE TABLE staff_sign_in_settings (
    id                     uuid        NOT NULL,
    tenant_id              uuid        NOT NULL,
    second_factor_required boolean     NOT NULL,
    created_at             timestamptz NOT NULL DEFAULT now(),
    updated_at             timestamptz NOT NULL DEFAULT now(),
    version                bigint      NOT NULL DEFAULT 0,
    CONSTRAINT pk_staff_sign_in_settings PRIMARY KEY (id),
    CONSTRAINT fk_staff_sign_in_settings_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE RESTRICT,
    CONSTRAINT uq_staff_sign_in_settings_tenant_id UNIQUE (tenant_id),
    CONSTRAINT ck_staff_sign_in_settings_version CHECK (version >= 0)
);

CREATE TRIGGER trg_staff_sign_in_settings_set_updated_at
    BEFORE UPDATE ON staff_sign_in_settings
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();
