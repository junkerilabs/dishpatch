-- Cumulative manager refund limits (KAN-254) sum one manager's refunds for a day and for an
-- order. The existing requested_by index does not carry the day, so this one does.
CREATE INDEX ix_refunds_tenant_id_requested_by_created_at
    ON refunds (tenant_id, requested_by, created_at);
