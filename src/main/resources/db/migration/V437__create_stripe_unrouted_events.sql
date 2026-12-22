-- Stripe events that reached the platform's Connect or platform webhook but name no connected
-- account Dishpatch knows (KAN-217). They belong to no restaurant yet, so they are global, not
-- tenant-owned. Each is kept once by Stripe's event id, so a redelivery is a duplicate insert, and
-- never processed: an operator looks at them, and an account connected later gets Stripe's own
-- redeliveries.
CREATE TABLE stripe_unrouted_events (
    id                uuid        NOT NULL,
    external_event_id text        NOT NULL,
    event_type        text        NOT NULL,
    endpoint          text        NOT NULL,
    account_id        text,
    payload           jsonb       NOT NULL,
    created_at        timestamptz NOT NULL DEFAULT now(),
    updated_at        timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT pk_stripe_unrouted_events PRIMARY KEY (id),
    CONSTRAINT uq_stripe_unrouted_events_external_event_id UNIQUE (external_event_id),
    CONSTRAINT ck_stripe_unrouted_events_endpoint CHECK (endpoint IN ('CONNECT', 'PLATFORM')),
    CONSTRAINT ck_stripe_unrouted_events_payload CHECK (jsonb_typeof(payload) = 'object')
);

CREATE TRIGGER trg_stripe_unrouted_events_set_updated_at
    BEFORE UPDATE ON stripe_unrouted_events
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();
