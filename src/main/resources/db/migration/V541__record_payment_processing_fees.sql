-- What Stripe really charged for each card payment (KAN-225), which international cards, currency
-- conversion or negotiated pricing can make differ from the order's estimate. The estimate is
-- copied from the order's snapshot when the payment starts; the charge, its balance transaction,
-- the actual fee and the difference are filled in once Stripe reports them.
ALTER TABLE payments ADD COLUMN estimated_processing_fee numeric(12, 2) NOT NULL DEFAULT 0;
ALTER TABLE payments ADD COLUMN charge_id text;
ALTER TABLE payments ADD COLUMN balance_transaction_id text;
ALTER TABLE payments ADD COLUMN actual_processing_fee numeric(12, 2);
ALTER TABLE payments ADD COLUMN processing_fee_difference numeric(12, 2);

ALTER TABLE payments ADD CONSTRAINT uq_payments_charge_id UNIQUE (charge_id);
ALTER TABLE payments ADD CONSTRAINT ck_payments_charge_id
    CHECK (length(charge_id) BETWEEN 1 AND 255);
ALTER TABLE payments ADD CONSTRAINT ck_payments_balance_transaction_id
    CHECK (length(balance_transaction_id) BETWEEN 1 AND 255);
ALTER TABLE payments ADD CONSTRAINT ck_payments_processing_fees
    CHECK (estimated_processing_fee >= 0 AND actual_processing_fee >= 0);
ALTER TABLE payments ADD CONSTRAINT ck_payments_actual_processing_fee
    CHECK ((balance_transaction_id IS NULL) = (actual_processing_fee IS NULL)
        AND (actual_processing_fee IS NULL) = (processing_fee_difference IS NULL));

-- Succeeded payments still waiting for their processing fee, for the job that flags them.
CREATE INDEX ix_payments_tenant_id_status_created_at ON payments (tenant_id, status, created_at);
