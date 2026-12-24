-- The console's activity log (KAN-163): one list over both audit logs, with what changed.
--
-- detail is a short text an operator reads, such as the old and new name. Events from before this
-- have none. Nothing secret goes in it. Both tables stay append-only.
ALTER TABLE audit_events
    ADD COLUMN detail text,
    ADD CONSTRAINT ck_audit_events_detail CHECK (length(detail) BETWEEN 1 AND 500),
    DROP CONSTRAINT ck_audit_events_actor_type,
    ADD CONSTRAINT ck_audit_events_actor_type CHECK (actor_type IN ('USER', 'OPERATOR', 'SYSTEM'));

-- tenant_id is the restaurant an operator acted on from outside it, such as when suspending it.
ALTER TABLE platform_audit_events
    ADD COLUMN tenant_id  uuid,
    ADD COLUMN actor_type text NOT NULL DEFAULT 'OPERATOR',
    ADD COLUMN detail     text,
    ADD CONSTRAINT fk_platform_audit_events_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE RESTRICT,
    ADD CONSTRAINT ck_platform_audit_events_actor_type CHECK (actor_type IN ('OPERATOR', 'SYSTEM')),
    ADD CONSTRAINT ck_platform_audit_events_detail CHECK (length(detail) BETWEEN 1 AND 500);

-- The console pages every restaurant's events newest first, or one restaurant's.
CREATE INDEX ix_audit_events_created_at ON audit_events (created_at DESC);
CREATE INDEX ix_platform_audit_events_tenant_id_created_at
    ON platform_audit_events (tenant_id, created_at DESC);

-- The identity module's published read model of both logs (ADR 0002), for platform operators only:
-- it spans every tenant. A row written before platform_audit_events had tenant_id names its
-- restaurant only as its target.
CREATE VIEW identity_audit_log AS
SELECT id, created_at, tenant_id, actor_type, actor_id, action, outcome, target_type, target_id,
       detail, client_ip, request_id
  FROM audit_events
UNION ALL
SELECT id, created_at,
       CASE WHEN tenant_id IS NULL AND target_type = 'tenant'
            THEN CAST(target_id AS uuid) ELSE tenant_id END,
       actor_type, actor_id, action, outcome, target_type, target_id, detail, client_ip, request_id
  FROM platform_audit_events;

-- Who a platform operator is, and nothing about how they sign in, like identity_user_directory.
CREATE VIEW identity_operator_directory AS
SELECT id AS operator_id, name FROM platform_operators;

-- Read-only for the application: V24's default privileges grant writes on every new relation.
DO
$$
BEGIN
    EXECUTE format('REVOKE INSERT, UPDATE, DELETE ON identity_audit_log, identity_operator_directory FROM %I',
                   '${runtime_role}');
END
$$;
