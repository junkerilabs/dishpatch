-- Cumulative manager refund limits (KAN-254) sum one manager's refunds for a day and for an
-- order. This index carries the day; it starts with the old (tenant_id, requested_by) index's
-- columns, which makes that one redundant.
CREATE INDEX ix_refunds_tenant_id_requested_by_created_at
    ON refunds (tenant_id, requested_by, created_at);

DROP INDEX ix_refunds_tenant_id_requested_by;
