-- KAN-251: password reset and invitation links are separate token pools. Existing rows cannot be
-- told apart, so they become RESET; an invitation issued before this deploy that is still pending
-- can be spent by a forgot-password request once, after which resending the invitation issues a
-- correctly typed link.
ALTER TABLE password_reset_tokens
    ADD COLUMN purpose text NOT NULL DEFAULT 'RESET',
    ADD CONSTRAINT ck_password_reset_tokens_purpose CHECK (purpose IN ('RESET', 'INVITATION'));

CREATE INDEX ix_password_reset_tokens_tenant_id_user_id_purpose_created_at
    ON password_reset_tokens (tenant_id, user_id, purpose, created_at);

-- Accepted password reset email requests, reserved in the request transaction so the hourly cap
-- holds while the email tasks are still queued (KAN-251).
CREATE TABLE password_reset_email_requests (
    id uuid NOT NULL DEFAULT gen_random_uuid(),
    tenant_id uuid NOT NULL,
    user_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT pk_password_reset_email_requests PRIMARY KEY (id),
    CONSTRAINT fk_password_reset_email_requests_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE CASCADE,
    CONSTRAINT fk_password_reset_email_requests_tenant_id_user_id FOREIGN KEY (tenant_id, user_id)
        REFERENCES users (tenant_id, id) ON DELETE CASCADE
);

CREATE TRIGGER trg_password_reset_email_requests_set_updated_at
    BEFORE UPDATE ON password_reset_email_requests
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE INDEX ix_password_reset_email_requests_tenant_id_user_id_created_at
    ON password_reset_email_requests (tenant_id, user_id, created_at);

-- Shared token buckets for the global and authenticated rate limits, so the aggregate limits hold
-- across instances (KAN-252). Not tenant-owned: a bucket is a client address or a signed-in user.
CREATE TABLE rate_limit_buckets (
    id uuid NOT NULL DEFAULT gen_random_uuid(),
    bucket_key text NOT NULL,
    tokens double precision NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT pk_rate_limit_buckets PRIMARY KEY (id),
    CONSTRAINT uq_rate_limit_buckets_bucket_key UNIQUE (bucket_key),
    CONSTRAINT ck_rate_limit_buckets_tokens CHECK (tokens >= 0)
);

CREATE TRIGGER trg_rate_limit_buckets_set_updated_at
    BEFORE UPDATE ON rate_limit_buckets
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE INDEX ix_rate_limit_buckets_updated_at ON rate_limit_buckets (updated_at);
