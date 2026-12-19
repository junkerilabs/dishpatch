-- Email address changes waiting for the user to confirm the new address (KAN-63). The new address
-- receives a single-use link; only the SHA-256 hash of its token is stored, and it is set when the
-- email is sent, so a request that is still queued has no token yet. A confirmed change keeps its
-- row (used_at set) until it expires, so the old address can be told; a newer request removes the
-- user's pending ones. The nightly cleanup deletes expired rows.
CREATE TABLE email_changes (
    id         uuid        NOT NULL,
    tenant_id  uuid        NOT NULL,
    user_id    uuid        NOT NULL,
    old_email  text        NOT NULL,
    new_email  text        NOT NULL,
    token_hash text,
    expires_at timestamptz NOT NULL,
    used_at    timestamptz,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT pk_email_changes PRIMARY KEY (id),
    CONSTRAINT fk_email_changes_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE RESTRICT,
    CONSTRAINT fk_email_changes_tenant_id_user_id FOREIGN KEY (tenant_id, user_id)
        REFERENCES users (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT uq_email_changes_token_hash UNIQUE (token_hash),
    CONSTRAINT ck_email_changes_token_hash CHECK (token_hash ~ '^[0-9a-f]{64}$'),
    CONSTRAINT ck_email_changes_old_email CHECK (length(old_email) BETWEEN 3 AND 254),
    CONSTRAINT ck_email_changes_new_email CHECK (
        new_email = lower(btrim(new_email))
        AND length(new_email) BETWEEN 3 AND 254
        AND position('@' IN new_email) > 1
    )
);

CREATE TRIGGER trg_email_changes_set_updated_at
    BEFORE UPDATE ON email_changes
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE INDEX ix_email_changes_tenant_id_user_id ON email_changes (tenant_id, user_id);
CREATE INDEX ix_email_changes_expires_at ON email_changes (expires_at);
