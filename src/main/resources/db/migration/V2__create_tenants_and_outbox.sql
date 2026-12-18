-- Shared tables every module builds on: tenants and the transactional outbox.
-- Conventions are recorded in docs/decisions/0011-database-conventions.md.

-- Audit timestamps are kept by the database so JPA and plain SQL updates behave the same.
CREATE FUNCTION set_updated_at() RETURNS trigger
    LANGUAGE plpgsql AS
$$
BEGIN
    NEW.updated_at := now();
    RETURN NEW;
END
$$;

-- One row per restaurant business. Not tenant-owned itself; every tenant-owned table points here.
CREATE TABLE tenants (
    id         uuid        NOT NULL,
    slug       text        NOT NULL,
    name       text        NOT NULL,
    status     text        NOT NULL DEFAULT 'active',
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    version    bigint      NOT NULL DEFAULT 0,
    CONSTRAINT pk_tenants PRIMARY KEY (id),
    CONSTRAINT uq_tenants_slug UNIQUE (slug),
    CONSTRAINT ck_tenants_slug CHECK (slug ~ '^[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?$'),
    CONSTRAINT ck_tenants_name CHECK (length(btrim(name)) BETWEEN 1 AND 200),
    CONSTRAINT ck_tenants_status CHECK (status IN ('active', 'suspended')),
    CONSTRAINT ck_tenants_version CHECK (version >= 0)
);

CREATE TRIGGER trg_tenants_set_updated_at
    BEFORE UPDATE ON tenants
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

-- Side effects written in the same transaction as the change that causes them (ADR 0005).
-- The dispatcher, its NOTIFY trigger and per-handler idempotency come with KAN-104.
CREATE TABLE outbox_events (
    id              uuid        NOT NULL,
    tenant_id       uuid        NOT NULL,
    event_type      text        NOT NULL,
    payload         jsonb       NOT NULL,
    correlation_id  text,
    status          text        NOT NULL DEFAULT 'pending',
    attempts        integer     NOT NULL DEFAULT 0,
    next_attempt_at timestamptz NOT NULL DEFAULT now(),
    last_error      text,
    sent_at         timestamptz,
    created_at      timestamptz NOT NULL DEFAULT now(),
    updated_at      timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT pk_outbox_events PRIMARY KEY (id),
    CONSTRAINT fk_outbox_events_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE RESTRICT,
    CONSTRAINT ck_outbox_events_event_type CHECK (event_type ~ '^[A-Za-z][A-Za-z0-9.]{0,99}$'),
    CONSTRAINT ck_outbox_events_payload CHECK (jsonb_typeof(payload) = 'object'),
    CONSTRAINT ck_outbox_events_status CHECK (status IN ('pending', 'sent', 'dead')),
    CONSTRAINT ck_outbox_events_attempts CHECK (attempts >= 0),
    CONSTRAINT ck_outbox_events_sent_at CHECK ((status = 'sent') = (sent_at IS NOT NULL))
);

CREATE TRIGGER trg_outbox_events_set_updated_at
    BEFORE UPDATE ON outbox_events
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

-- Tenant-scoped reads (admin views, replay) and the foreign key.
CREATE INDEX ix_outbox_events_tenant_id_created_at ON outbox_events (tenant_id, created_at);
-- The dispatcher claims due pending events oldest first.
CREATE INDEX ix_outbox_events_pending_next_attempt_at ON outbox_events (next_attempt_at)
    WHERE status = 'pending';
-- The cleanup job deletes sent events after the retention period.
CREATE INDEX ix_outbox_events_sent_sent_at ON outbox_events (sent_at)
    WHERE status = 'sent';
