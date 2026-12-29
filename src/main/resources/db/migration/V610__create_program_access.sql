-- Programs from outside, such as a chat assistant, that an owner or manager lets act for them with
-- limited rights (KAN-372).

-- A program registers itself before anyone approves it, so it belongs to no restaurant. What it says
-- about itself is unchecked.
CREATE TABLE outside_programs (
    id            uuid        NOT NULL,
    client_id     text        NOT NULL,
    name          text        NOT NULL,
    redirect_uris text[]      NOT NULL,
    last_used_at  timestamptz NOT NULL,
    created_at    timestamptz NOT NULL DEFAULT now(),
    updated_at    timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT pk_outside_programs PRIMARY KEY (id),
    CONSTRAINT uq_outside_programs_client_id UNIQUE (client_id),
    CONSTRAINT ck_outside_programs_name CHECK (length(name) BETWEEN 1 AND 80),
    CONSTRAINT ck_outside_programs_redirect_uris CHECK (cardinality(redirect_uris) BETWEEN 1 AND 10)
);

CREATE TRIGGER trg_outside_programs_set_updated_at
    BEFORE UPDATE ON outside_programs
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

-- The nightly cleanup of programs nobody uses.
CREATE INDEX ix_outside_programs_last_used_at ON outside_programs (last_used_at);

-- What one person lets one program do in their restaurant. Taking it back deletes the row and, with
-- it, every session; the audit log keeps that it was there.
CREATE TABLE program_connections (
    id           uuid        NOT NULL,
    tenant_id    uuid        NOT NULL,
    user_id      uuid        NOT NULL,
    program_id   uuid        NOT NULL,
    scopes       text[]      NOT NULL,
    approved_at  timestamptz NOT NULL,
    last_used_at timestamptz,
    created_at   timestamptz NOT NULL DEFAULT now(),
    updated_at   timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT pk_program_connections PRIMARY KEY (id),
    CONSTRAINT uq_program_connections_tenant_id_id UNIQUE (tenant_id, id),
    CONSTRAINT uq_program_connections_tenant_id_user_id_program_id
        UNIQUE (tenant_id, user_id, program_id),
    CONSTRAINT fk_program_connections_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE CASCADE,
    CONSTRAINT fk_program_connections_tenant_id_user_id FOREIGN KEY (tenant_id, user_id)
        REFERENCES users (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT fk_program_connections_program_id FOREIGN KEY (program_id)
        REFERENCES outside_programs (id) ON DELETE RESTRICT,
    CONSTRAINT ck_program_connections_scopes CHECK (cardinality(scopes) > 0)
);

CREATE TRIGGER trg_program_connections_set_updated_at
    BEFORE UPDATE ON program_connections
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

-- The foreign key to outside_programs.
CREATE INDEX ix_program_connections_program_id ON program_connections (program_id);

CALL isolate_tenant_rows('program_connections');

-- One installation of the program: the code it got at the approval, then the refresh token it holds
-- now, the one before it, and what all of them share. Only hashes are kept.
CREATE TABLE program_sessions (
    id                       uuid        NOT NULL,
    tenant_id                uuid        NOT NULL,
    connection_id            uuid        NOT NULL,
    resource                 text        NOT NULL,
    redirect_uri             text        NOT NULL,
    code_challenge           text        NOT NULL,
    code_hash                text        NOT NULL,
    code_used_at             timestamptz,
    family_hash              text,
    refresh_token_hash       text,
    previous_token_hash      text,
    refreshed_at             timestamptz,
    expires_at               timestamptz NOT NULL,
    created_at               timestamptz NOT NULL DEFAULT now(),
    updated_at               timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT pk_program_sessions PRIMARY KEY (id),
    CONSTRAINT uq_program_sessions_tenant_id_id UNIQUE (tenant_id, id),
    CONSTRAINT fk_program_sessions_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE CASCADE,
    CONSTRAINT fk_program_sessions_tenant_id_connection_id FOREIGN KEY (tenant_id, connection_id)
        REFERENCES program_connections (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT ck_program_sessions_code_hash CHECK (code_hash ~ '^[0-9a-f]{64}$'),
    CONSTRAINT ck_program_sessions_refresh_token_hash
        CHECK (refresh_token_hash ~ '^[0-9a-f]{64}$'),
    CONSTRAINT ck_program_sessions_previous_token_hash
        CHECK (previous_token_hash ~ '^[0-9a-f]{64}$'),
    CONSTRAINT ck_program_sessions_family_hash CHECK (family_hash ~ '^[0-9a-f]{64}$'),
    CONSTRAINT ck_program_sessions_refresh_token
        CHECK ((refresh_token_hash IS NULL) = (code_used_at IS NULL)
            AND (refresh_token_hash IS NULL) = (family_hash IS NULL)
            AND (refresh_token_hash IS NULL) = (refreshed_at IS NULL))
);

CREATE TRIGGER trg_program_sessions_set_updated_at
    BEFORE UPDATE ON program_sessions
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

-- The foreign key to program_connections.
CREATE INDEX ix_program_sessions_tenant_id_connection_id
    ON program_sessions (tenant_id, connection_id);

-- The nightly cleanup.
CREATE INDEX ix_program_sessions_expires_at ON program_sessions (expires_at);

CALL isolate_tenant_rows('program_sessions');

-- Off until an owner turns it on.
ALTER TABLE staff_sign_in_settings
    ADD COLUMN programs_allowed boolean NOT NULL DEFAULT false;
