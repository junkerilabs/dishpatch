-- What a chat assistant asked for in someone's name (KAN-399): which tool, for which location and
-- days, and when. Never the answer, and nothing about a guest.
-- The connection and the program's name are kept as plain values, so an owner can still see what a
-- program asked after they disconnected it.
CREATE TABLE program_calls (
    id            uuid        NOT NULL,
    tenant_id     uuid        NOT NULL,
    user_id       uuid        NOT NULL,
    connection_id uuid        NOT NULL,
    program_name  text        NOT NULL,
    tool          text        NOT NULL,
    title         text        NOT NULL,
    -- Empty when the assistant named none and got every location the person may see.
    location_name text,
    period_start  date,
    period_end    date,
    outcome       text        NOT NULL,
    created_at    timestamptz NOT NULL DEFAULT now(),
    updated_at    timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT pk_program_calls PRIMARY KEY (id),
    CONSTRAINT fk_program_calls_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE CASCADE,
    CONSTRAINT fk_program_calls_tenant_id_user_id FOREIGN KEY (tenant_id, user_id)
        REFERENCES users (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT ck_program_calls_program_name CHECK (length(program_name) BETWEEN 1 AND 80),
    CONSTRAINT ck_program_calls_tool CHECK (length(tool) BETWEEN 1 AND 64),
    CONSTRAINT ck_program_calls_title CHECK (length(title) BETWEEN 1 AND 100),
    CONSTRAINT ck_program_calls_location_name CHECK (length(location_name) BETWEEN 1 AND 100),
    CONSTRAINT ck_program_calls_outcome CHECK (outcome IN ('ANSWERED', 'REFUSED', 'FAILED'))
);

CREATE TRIGGER trg_program_calls_set_updated_at
    BEFORE UPDATE ON program_calls
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

-- An owner reads everyone's or one connection's, a manager their own, newest first.
CREATE INDEX ix_program_calls_tenant_id_created_at ON program_calls (tenant_id, created_at DESC);
CREATE INDEX ix_program_calls_tenant_id_connection_id_created_at
    ON program_calls (tenant_id, connection_id, created_at DESC);
CREATE INDEX ix_program_calls_tenant_id_user_id_created_at
    ON program_calls (tenant_id, user_id, created_at DESC);

-- The nightly cleanup.
CREATE INDEX ix_program_calls_created_at ON program_calls (created_at);

CALL isolate_tenant_rows('program_calls');
