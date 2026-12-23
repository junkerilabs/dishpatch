-- Two restaurants can share one Stripe account, so the same PaymentIntent or refund id can
-- legitimately belong to both (KAN-273), as V449 already allowed for webhook event ids. Scope
-- the external-id uniques to the tenant; lookups already run tenant-filtered, so neither
-- restaurant can see or settle the other's payment or refund.
ALTER TABLE payments
    DROP CONSTRAINT uq_payments_provider_external_id,
    ADD CONSTRAINT uq_payments_tenant_id_provider_external_id
        UNIQUE (tenant_id, provider, external_id);

ALTER TABLE refunds
    DROP CONSTRAINT uq_refunds_external_id,
    ADD CONSTRAINT uq_refunds_tenant_id_external_id
        UNIQUE (tenant_id, external_id);
