-- An operator works inside one restaurant for up to an hour (KAN-349). Their access token names the
-- row, which every request reads, so ending it stops the token at once.
CREATE TABLE operator_access_sessions (
    id          uuid        NOT NULL,
    operator_id uuid        NOT NULL,
    tenant_id   uuid        NOT NULL,
    expires_at  timestamptz NOT NULL,
    ended_at    timestamptz,
    created_at  timestamptz NOT NULL DEFAULT now(),
    updated_at  timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT pk_operator_access_sessions PRIMARY KEY (id),
    CONSTRAINT fk_operator_access_sessions_operator_id FOREIGN KEY (operator_id)
        REFERENCES platform_operators (id) ON DELETE CASCADE,
    CONSTRAINT fk_operator_access_sessions_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE CASCADE
);

CREATE TRIGGER trg_operator_access_sessions_set_updated_at
    BEFORE UPDATE ON operator_access_sessions
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE INDEX ix_operator_access_sessions_operator_id ON operator_access_sessions (operator_id);
CREATE INDEX ix_operator_access_sessions_tenant_id ON operator_access_sessions (tenant_id);

CALL isolate_tenant_rows('operator_access_sessions');
