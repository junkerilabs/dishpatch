-- The manager or owner who approved what a staff member did, so that money given back counts for the
-- person who decided it. Empty when nobody had to.
ALTER TABLE order_status_history
    ADD COLUMN approved_by uuid,
    ADD CONSTRAINT fk_order_status_history_tenant_id_approved_by
        FOREIGN KEY (tenant_id, approved_by) REFERENCES users (tenant_id, id) ON DELETE RESTRICT
        NOT VALID;

CREATE INDEX ix_order_status_history_tenant_id_approved_by
    ON order_status_history (tenant_id, approved_by)
    WHERE approved_by IS NOT NULL;
