-- Indexes for the staff ledger lists and exports (KAN-128), which read every member's rows newest
-- first by (created_at, id) and page by keyset on the same two columns. One member's history keeps
-- using ix_loyalty_ledger_entries_tenant_id_member_id_created_at.

CREATE INDEX ix_loyalty_ledger_entries_tenant_id_created_at_id
    ON loyalty_ledger_entries (tenant_id, created_at DESC, id DESC);

-- The redemption list reads only REDEEM rows, a small share of the ledger.
CREATE INDEX ix_loyalty_ledger_entries_tenant_id_redeem_created_at_id
    ON loyalty_ledger_entries (tenant_id, created_at DESC, id DESC)
    WHERE entry_type = 'REDEEM';
