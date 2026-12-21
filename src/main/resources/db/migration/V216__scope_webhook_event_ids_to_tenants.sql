-- Stripe webhooks (KAN-114, KAN-119). A Stripe account sends each event to every endpoint it has,
-- so two restaurants sharing an account both receive it under the same id. Holding the id once per
-- restaurant, not once overall, lets each store and process its own copy: a copy that reaches the
-- wrong restaurant first and is ignored there no longer blocks the right one. A redelivery to the
-- same restaurant is still refused.

ALTER TABLE integration_events
    DROP CONSTRAINT uq_integration_events_provider_external_event_id,
    ADD CONSTRAINT uq_integration_events_tenant_id_provider_external_event_id
        UNIQUE (tenant_id, provider, external_event_id);
