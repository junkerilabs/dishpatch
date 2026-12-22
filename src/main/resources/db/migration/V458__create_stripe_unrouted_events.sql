-- Stripe events that reached the platform's Connect or platform webhook and name a connected
-- account no location has (KAN-217). They belong to no restaurant yet, so they are global, not
-- tenant-owned. Each is kept once by Stripe's event id, so a redelivery is a duplicate insert, and
-- never processed: an operator looks at them, and an account connected later gets Stripe's own
-- redeliveries. Only what identifies the event is kept, not its payload, which can hold customer
-- data. Events that name no account at all are only logged.
CREATE TABLE stripe_unrouted_events (
    id                uuid        NOT NULL,
    external_event_id text        NOT NULL,
    event_type        text        NOT NULL,
    endpoint          text        NOT NULL,
    account_id        text        NOT NULL,
    created_at        timestamptz NOT NULL DEFAULT now(),
    updated_at        timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT pk_stripe_unrouted_events PRIMARY KEY (id),
    CONSTRAINT uq_stripe_unrouted_events_external_event_id UNIQUE (external_event_id),
    CONSTRAINT ck_stripe_unrouted_events_endpoint CHECK (endpoint IN ('CONNECT', 'PLATFORM'))
);

CREATE TRIGGER trg_stripe_unrouted_events_set_updated_at
    BEFORE UPDATE ON stripe_unrouted_events
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();
