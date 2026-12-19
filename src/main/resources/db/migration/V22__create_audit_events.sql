-- Security audit log (KAN-176): one append-only row per security-relevant action in a tenant.
-- Rows are never changed or removed: the triggers below refuse UPDATE, DELETE and TRUNCATE for
-- every database user, the table owner included. Only a migration that drops them could.
-- The actor and the target are kept as plain values, not foreign keys, so the record outlives
-- the users it names.
CREATE TABLE audit_events (
    id          uuid        NOT NULL,
    tenant_id   uuid        NOT NULL,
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
    CONSTRAINT pk_audit_events PRIMARY KEY (id),
    -- Audit rows are records that must outlive day-to-day changes, so a tenant is never cascaded
    -- into them.
    CONSTRAINT fk_audit_events_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE RESTRICT,
    CONSTRAINT ck_audit_events_action CHECK (action ~ '^[A-Z][A-Z0-9_]{2,63}$'),
    CONSTRAINT ck_audit_events_outcome CHECK (outcome IN ('SUCCESS', 'FAILURE', 'DENIED')),
    CONSTRAINT ck_audit_events_target_type CHECK (length(target_type) BETWEEN 1 AND 64),
    CONSTRAINT ck_audit_events_target_id CHECK (length(target_id) BETWEEN 1 AND 254),
    CONSTRAINT ck_audit_events_client_ip CHECK (length(client_ip) BETWEEN 1 AND 64),
    CONSTRAINT ck_audit_events_user_agent CHECK (length(user_agent) <= 500),
    CONSTRAINT ck_audit_events_request_id CHECK (length(request_id) BETWEEN 1 AND 100)
);

-- Kept for the schema conventions; an update is refused by the trigger below before it applies.
CREATE TRIGGER trg_audit_events_set_updated_at
    BEFORE UPDATE ON audit_events
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE FUNCTION refuse_audit_event_change() RETURNS trigger
    LANGUAGE plpgsql AS
$$
BEGIN
    RAISE EXCEPTION 'audit_events is append-only: % is not allowed', TG_OP
        USING ERRCODE = 'insufficient_privilege';
END;
$$;

CREATE TRIGGER trg_audit_events_append_only
    BEFORE UPDATE OR DELETE ON audit_events
    FOR EACH ROW EXECUTE FUNCTION refuse_audit_event_change();

CREATE TRIGGER trg_audit_events_no_truncate
    BEFORE TRUNCATE ON audit_events
    FOR EACH STATEMENT EXECUTE FUNCTION refuse_audit_event_change();

-- The admin list pages a tenant's events newest first, optionally for one action or actor.
CREATE INDEX ix_audit_events_tenant_id_created_at ON audit_events (tenant_id, created_at DESC);
CREATE INDEX ix_audit_events_tenant_id_actor_id ON audit_events (tenant_id, actor_id);
