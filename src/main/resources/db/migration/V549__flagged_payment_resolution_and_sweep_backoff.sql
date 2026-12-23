-- Flagged payments queue (KAN-257): a flag can be resolved by staff, with who, when and how.
ALTER TABLE payments
    ADD COLUMN flag_resolved_at timestamptz,
    ADD COLUMN flag_resolved_by uuid,
    ADD COLUMN flag_resolution  text,
    ADD CONSTRAINT ck_payments_flag_resolution
        CHECK (length(flag_resolution) BETWEEN 1 AND 500),
    ADD CONSTRAINT ck_payments_flag_resolved
        CHECK ((flag_resolved_at IS NULL) = (flag_resolved_by IS NULL)
               AND (flag_resolved_at IS NULL) = (flag_resolution IS NULL)
               AND (flag_resolved_at IS NULL OR flag_reason IS NOT NULL));

-- The flagged queue, oldest flag first, per tenant. Only open flags are indexed, so the set is
-- small and a manager's location filter runs over it without its own column.
CREATE INDEX ix_payments_tenant_id_flagged_at
    ON payments (tenant_id, flagged_at)
    WHERE flag_reason IS NOT NULL AND flag_resolved_at IS NULL;

-- Abandoned-order sweep backoff (KAN-258): orders the sweep leaves carry when to check again
-- and how many times they were left, so stuck orders leave the head of the batch.
ALTER TABLE orders
    ADD COLUMN sweep_attempts      integer NOT NULL DEFAULT 0,
    ADD COLUMN sweep_next_check_at timestamptz,
    ADD CONSTRAINT ck_orders_sweep_attempts CHECK (sweep_attempts >= 0);
