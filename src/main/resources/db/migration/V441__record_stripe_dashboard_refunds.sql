-- Refunds made in a restaurant's own Stripe Dashboard (KAN-224) are recorded from Stripe's events,
-- so a refund now says where it was made, and only a Dishpatch refund names who asked. Stripe does
-- not return the application fee on a Dashboard refund, so Dishpatch returns its share itself and
-- records what went back and the provider's id for it.
ALTER TABLE refunds ADD COLUMN source text NOT NULL DEFAULT 'DISHPATCH';
ALTER TABLE refunds ALTER COLUMN requested_by DROP NOT NULL;
ALTER TABLE refunds ADD COLUMN fee_returned numeric(12, 2) NOT NULL DEFAULT 0;
ALTER TABLE refunds ADD COLUMN fee_refund_id text;

ALTER TABLE refunds ADD CONSTRAINT ck_refunds_source
    CHECK (source IN ('DISHPATCH', 'STRIPE_DASHBOARD'));
ALTER TABLE refunds ADD CONSTRAINT ck_refunds_requested_by
    CHECK ((source = 'DISHPATCH') = (requested_by IS NOT NULL));
ALTER TABLE refunds ADD CONSTRAINT ck_refunds_fee_returned CHECK (fee_returned >= 0);
ALTER TABLE refunds ADD CONSTRAINT ck_refunds_fee_refund_id
    CHECK (length(fee_refund_id) BETWEEN 1 AND 255);
