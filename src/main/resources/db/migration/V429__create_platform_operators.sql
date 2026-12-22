-- Platform operators (KAN-154): the people who run the platform, kept apart from every tenant's
-- users. Their accounts, refresh tokens and tenantless audit entries live in global tables, so no
-- tenant query can ever reach them.
CREATE TABLE platform_operators (
    id                 uuid        NOT NULL,
    email              text        NOT NULL,
    password_hash      text        NOT NULL,
    name               text        NOT NULL,
    role               text        NOT NULL DEFAULT 'OPERATOR',
    status             text        NOT NULL DEFAULT 'ACTIVE',
    failed_login_count integer     NOT NULL DEFAULT 0,
    locked_until       timestamptz,
    last_sign_in_at    timestamptz,
    version            bigint      NOT NULL DEFAULT 0,
    created_at         timestamptz NOT NULL DEFAULT now(),
    updated_at         timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT pk_platform_operators PRIMARY KEY (id),
    CONSTRAINT uq_platform_operators_email UNIQUE (email),
    CONSTRAINT ck_platform_operators_email CHECK (
        email = lower(btrim(email)) AND length(email) BETWEEN 3 AND 254 AND position('@' IN email) > 1
    ),
    CONSTRAINT ck_platform_operators_password_hash CHECK (length(password_hash) BETWEEN 1 AND 500),
    CONSTRAINT ck_platform_operators_name CHECK (length(btrim(name)) BETWEEN 1 AND 200),
    -- One role today; more are added here when the platform needs them.
    CONSTRAINT ck_platform_operators_role CHECK (role IN ('OPERATOR')),
    CONSTRAINT ck_platform_operators_status CHECK (status IN ('ACTIVE', 'DISABLED')),
    CONSTRAINT ck_platform_operators_failed_login_count CHECK (failed_login_count >= 0),
    CONSTRAINT ck_platform_operators_version CHECK (version >= 0)
);

CREATE TRIGGER trg_platform_operators_set_updated_at
    BEFORE UPDATE ON platform_operators
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

-- Operator refresh tokens: SHA-256 hashes in rotation families, like tenant users' tokens.
CREATE TABLE operator_refresh_tokens (
    id          uuid        NOT NULL,
    operator_id uuid        NOT NULL,
    family_id   uuid        NOT NULL,
    token_hash  text        NOT NULL,
    expires_at  timestamptz NOT NULL,
    used_at     timestamptz,
    revoked_at  timestamptz,
    created_at  timestamptz NOT NULL DEFAULT now(),
    updated_at  timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT pk_operator_refresh_tokens PRIMARY KEY (id),
    CONSTRAINT fk_operator_refresh_tokens_operator_id FOREIGN KEY (operator_id)
        REFERENCES platform_operators (id) ON DELETE CASCADE,
    CONSTRAINT uq_operator_refresh_tokens_token_hash UNIQUE (token_hash),
    CONSTRAINT ck_operator_refresh_tokens_token_hash CHECK (token_hash ~ '^[0-9a-f]{64}$')
);

CREATE TRIGGER trg_operator_refresh_tokens_set_updated_at
    BEFORE UPDATE ON operator_refresh_tokens
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE INDEX ix_operator_refresh_tokens_operator_id ON operator_refresh_tokens (operator_id);
CREATE INDEX ix_operator_refresh_tokens_family_id ON operator_refresh_tokens (family_id);
CREATE INDEX ix_operator_refresh_tokens_expires_at ON operator_refresh_tokens (expires_at);

-- Who acted: a tenant's own user or a platform operator. An operator's action on a tenant goes to
-- that tenant's log, so its owners can see it.
ALTER TABLE audit_events
    ADD COLUMN actor_type text NOT NULL DEFAULT 'USER',
    ADD CONSTRAINT ck_audit_events_actor_type CHECK (actor_type IN ('USER', 'OPERATOR'));

-- Operator actions that belong to no tenant, such as changing a plan. Append-only, like
-- audit_events; the actor is a plain value so the record outlives the operator.
CREATE TABLE platform_audit_events (
    id          uuid        NOT NULL,
    actor_id    uuid,
    action      text        NOT NULL,
    outcome     text        NOT NULL,
    target_type text,
    target_id   text,
    client_ip   text,
    user_agent  text,
    request_id  text,
    created_at  timestamptz NOT NULL DEFAULT now(),
    updated_at  timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT pk_platform_audit_events PRIMARY KEY (id),
    CONSTRAINT ck_platform_audit_events_action CHECK (action ~ '^[A-Z][A-Z0-9_]{2,63}$'),
    CONSTRAINT ck_platform_audit_events_outcome CHECK (outcome IN ('SUCCESS', 'FAILURE', 'DENIED')),
    CONSTRAINT ck_platform_audit_events_target_type CHECK (length(target_type) BETWEEN 1 AND 64),
    CONSTRAINT ck_platform_audit_events_target_id CHECK (length(target_id) BETWEEN 1 AND 254),
    CONSTRAINT ck_platform_audit_events_client_ip CHECK (length(client_ip) BETWEEN 1 AND 64),
    CONSTRAINT ck_platform_audit_events_user_agent CHECK (length(user_agent) <= 500),
    CONSTRAINT ck_platform_audit_events_request_id CHECK (length(request_id) BETWEEN 1 AND 100)
);

-- Names the table it guards, now that two logs share it.
CREATE OR REPLACE FUNCTION refuse_audit_event_change() RETURNS trigger
    LANGUAGE plpgsql AS
$$
BEGIN
    RAISE EXCEPTION '% is append-only: % is not allowed', TG_TABLE_NAME, TG_OP
        USING ERRCODE = 'insufficient_privilege';
END;
$$;

CREATE TRIGGER trg_platform_audit_events_set_updated_at
    BEFORE UPDATE ON platform_audit_events
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE TRIGGER trg_platform_audit_events_append_only
    BEFORE UPDATE OR DELETE ON platform_audit_events
    FOR EACH ROW EXECUTE FUNCTION refuse_audit_event_change();

CREATE TRIGGER trg_platform_audit_events_no_truncate
    BEFORE TRUNCATE ON platform_audit_events
    FOR EACH STATEMENT EXECUTE FUNCTION refuse_audit_event_change();

CREATE INDEX ix_platform_audit_events_created_at ON platform_audit_events (created_at DESC);
CREATE INDEX ix_platform_audit_events_actor_id ON platform_audit_events (actor_id);
