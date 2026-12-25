-- A location or an order with a history cannot be deleted (KAN-292, ADR 0011). Deleting a location
-- used to delete its reviews, print jobs, Stripe events and plan history with it, and deleting an
-- order its print jobs. The application only archives locations and never deletes orders, so
-- this stops a delete by hand or by a later change. No row changes here.

ALTER TABLE print_jobs
    DROP CONSTRAINT fk_print_jobs_tenant_id_location_id,
    DROP CONSTRAINT fk_print_jobs_tenant_id_order_id,
    ADD CONSTRAINT fk_print_jobs_tenant_id_location_id FOREIGN KEY (tenant_id, location_id)
        REFERENCES locations (tenant_id, id) ON DELETE RESTRICT,
    ADD CONSTRAINT fk_print_jobs_tenant_id_order_id FOREIGN KEY (tenant_id, order_id)
        REFERENCES orders (tenant_id, id) ON DELETE RESTRICT;

ALTER TABLE reviews
    DROP CONSTRAINT fk_reviews_tenant_id_location_id,
    ADD CONSTRAINT fk_reviews_tenant_id_location_id FOREIGN KEY (tenant_id, location_id)
        REFERENCES locations (tenant_id, id) ON DELETE RESTRICT;

ALTER TABLE integration_events
    DROP CONSTRAINT fk_integration_events_tenant_id_location_id,
    DROP CONSTRAINT fk_integration_events_tenant_id,
    ADD CONSTRAINT fk_integration_events_tenant_id_location_id FOREIGN KEY (tenant_id, location_id)
        REFERENCES locations (tenant_id, id) ON DELETE RESTRICT,
    ADD CONSTRAINT fk_integration_events_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE RESTRICT;

ALTER TABLE location_subscriptions
    DROP CONSTRAINT fk_location_subscriptions_tenant_id_location_id,
    ADD CONSTRAINT fk_location_subscriptions_tenant_id_location_id FOREIGN KEY (tenant_id, location_id)
        REFERENCES locations (tenant_id, id) ON DELETE RESTRICT;

ALTER TABLE location_subscription_events
    DROP CONSTRAINT fk_location_subscription_events_tenant_id_location_id,
    ADD CONSTRAINT fk_location_subscription_events_tenant_id_location_id FOREIGN KEY (tenant_id, location_id)
        REFERENCES locations (tenant_id, id) ON DELETE RESTRICT;
