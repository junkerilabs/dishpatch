-- Passkeys: signing in with the device's own screen lock instead of a password (KAN-190). The
-- columns hold what WebAuthn has a server keep for each credential; nothing here is a secret.
CREATE TABLE user_passkeys (
    id                 uuid        NOT NULL,
    tenant_id          uuid        NOT NULL,
    user_id            uuid        NOT NULL,
    label              text        NOT NULL,
    -- The website host the passkey was made on; browsers offer it only there.
    site               text        NOT NULL,
    credential_id      bytea       NOT NULL,
    public_key         bytea       NOT NULL,
    attestation_object bytea       NOT NULL,
    client_data_json   bytea       NOT NULL,
    signature_count    bigint      NOT NULL,
    transports         text        NOT NULL,
    user_verified      boolean     NOT NULL,
    backup_eligible    boolean     NOT NULL,
    backed_up          boolean     NOT NULL,
    last_used_at       timestamptz,
    created_at         timestamptz NOT NULL DEFAULT now(),
    updated_at         timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT pk_user_passkeys PRIMARY KEY (id),
    CONSTRAINT fk_user_passkeys_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE RESTRICT,
    CONSTRAINT fk_user_passkeys_tenant_id_user_id FOREIGN KEY (tenant_id, user_id)
        REFERENCES users (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT uq_user_passkeys_tenant_id_credential_id UNIQUE (tenant_id, credential_id),
    CONSTRAINT ck_user_passkeys_label CHECK (length(btrim(label)) BETWEEN 1 AND 100),
    CONSTRAINT ck_user_passkeys_credential_id CHECK (octet_length(credential_id) <= 1023),
    CONSTRAINT ck_user_passkeys_signature_count CHECK (signature_count >= 0)
);

CREATE TRIGGER trg_user_passkeys_set_updated_at
    BEFORE UPDATE ON user_passkeys
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE INDEX ix_user_passkeys_tenant_id_user_id ON user_passkeys (tenant_id, user_id);

-- One attempt to add or use a passkey, between the challenge we send and the browser's answer. An
-- attempt is deleted when it is answered, so each challenge works once.
CREATE TABLE passkey_ceremonies (
    id         uuid        NOT NULL,
    tenant_id  uuid        NOT NULL,
    -- The signed-in person adding a passkey; empty for a sign-in, where nobody is known yet.
    user_id    uuid,
    challenge  bytea       NOT NULL,
    origin     text        NOT NULL,
    expires_at timestamptz NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT pk_passkey_ceremonies PRIMARY KEY (id),
    CONSTRAINT fk_passkey_ceremonies_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE RESTRICT,
    CONSTRAINT fk_passkey_ceremonies_tenant_id_user_id FOREIGN KEY (tenant_id, user_id)
        REFERENCES users (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT ck_passkey_ceremonies_challenge CHECK (octet_length(challenge) >= 16)
);

CREATE TRIGGER trg_passkey_ceremonies_set_updated_at
    BEFORE UPDATE ON passkey_ceremonies
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE INDEX ix_passkey_ceremonies_tenant_id_user_id ON passkey_ceremonies (tenant_id, user_id);
CREATE INDEX ix_passkey_ceremonies_expires_at ON passkey_ceremonies (expires_at);
