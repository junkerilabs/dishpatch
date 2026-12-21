-- Each location's plan and billing state, set by a platform operator, and the history of every
-- change (KAN-162). Billing is manual for now: the state only drives warnings, never a block.
CREATE TABLE location_subscriptions (
    id             uuid        NOT NULL,
    tenant_id      uuid        NOT NULL,
    location_id    uuid        NOT NULL,
    plan_id        uuid        NOT NULL,
    status         text        NOT NULL,
    trial_ends_at  timestamptz,
    paid_through   timestamptz,
    canceled_at    timestamptz,
    note           text,
    created_at     timestamptz NOT NULL DEFAULT now(),
    updated_at     timestamptz NOT NULL DEFAULT now(),
    version        bigint      NOT NULL DEFAULT 0,
    CONSTRAINT pk_location_subscriptions PRIMARY KEY (id),
    CONSTRAINT uq_location_subscriptions_location_id UNIQUE (tenant_id, location_id),
    CONSTRAINT fk_location_subscriptions_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE RESTRICT,
    CONSTRAINT fk_location_subscriptions_tenant_id_location_id FOREIGN KEY (tenant_id, location_id)
        REFERENCES locations (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT fk_location_subscriptions_plan_id FOREIGN KEY (plan_id)
        REFERENCES plans (id) ON DELETE RESTRICT,
    CONSTRAINT ck_location_subscriptions_status
        CHECK (status IN ('TRIALING', 'ACTIVE', 'PAST_DUE', 'PAUSED', 'CANCELED')),
    CONSTRAINT ck_location_subscriptions_note CHECK (length(note) <= 500),
    CONSTRAINT ck_location_subscriptions_version CHECK (version >= 0)
);

CREATE TRIGGER trg_location_subscriptions_set_updated_at
    BEFORE UPDATE ON location_subscriptions
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE INDEX ix_location_subscriptions_plan_id ON location_subscriptions (plan_id);

-- One row per change; never updated.
CREATE TABLE location_subscription_events (
    id           uuid        NOT NULL,
    tenant_id    uuid        NOT NULL,
    location_id  uuid        NOT NULL,
    from_status  text,
    to_status    text        NOT NULL,
    from_plan_id uuid,
    to_plan_id   uuid        NOT NULL,
    note         text,
    operator_id  uuid,
    created_at   timestamptz NOT NULL DEFAULT now(),
    updated_at   timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT pk_location_subscription_events PRIMARY KEY (id),
    CONSTRAINT fk_location_subscription_events_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE RESTRICT,
    CONSTRAINT fk_location_subscription_events_tenant_id_location_id
        FOREIGN KEY (tenant_id, location_id) REFERENCES locations (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT fk_location_subscription_events_from_plan_id FOREIGN KEY (from_plan_id)
        REFERENCES plans (id) ON DELETE RESTRICT,
    CONSTRAINT fk_location_subscription_events_to_plan_id FOREIGN KEY (to_plan_id)
        REFERENCES plans (id) ON DELETE RESTRICT,
    CONSTRAINT ck_location_subscription_events_note CHECK (length(note) <= 500)
);

-- Rows are never updated; the trigger keeps the shared audit-timestamp convention all the same.
CREATE TRIGGER trg_location_subscription_events_set_updated_at
    BEFORE UPDATE ON location_subscription_events
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

-- A location's history, newest first.
CREATE INDEX ix_location_subscription_events_location
    ON location_subscription_events (tenant_id, location_id, created_at DESC);

CREATE INDEX ix_location_subscription_events_from_plan_id
    ON location_subscription_events (from_plan_id);
CREATE INDEX ix_location_subscription_events_to_plan_id
    ON location_subscription_events (to_plan_id);
