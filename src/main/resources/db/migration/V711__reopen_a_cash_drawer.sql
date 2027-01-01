-- KAN-498: a manager opens the last closed drawer again after a mistake. The first count stays here,
-- with who counted it, who opened the drawer again and why. A financial record like the session.
CREATE TABLE drawer_recounts (
    id                 uuid           NOT NULL,
    tenant_id          uuid           NOT NULL,
    drawer_session_id  uuid           NOT NULL,
    counted            numeric(12, 2) NOT NULL,
    expected           numeric(12, 2) NOT NULL,
    closed_at          timestamptz    NOT NULL,
    closed_by          uuid           NOT NULL,
    close_approved_by  uuid,
    reopened_at        timestamptz    NOT NULL,
    reopened_by        uuid           NOT NULL,
    reopen_approved_by uuid,
    reason             text           NOT NULL,
    created_at         timestamptz    NOT NULL DEFAULT now(),
    updated_at         timestamptz    NOT NULL DEFAULT now(),
    CONSTRAINT pk_drawer_recounts PRIMARY KEY (id),
    CONSTRAINT fk_drawer_recounts_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE RESTRICT,
    CONSTRAINT fk_drawer_recounts_tenant_id_drawer_session_id
        FOREIGN KEY (tenant_id, drawer_session_id)
        REFERENCES drawer_sessions (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_drawer_recounts_tenant_id_closed_by FOREIGN KEY (tenant_id, closed_by)
        REFERENCES users (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_drawer_recounts_tenant_id_close_approved_by
        FOREIGN KEY (tenant_id, close_approved_by)
        REFERENCES users (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_drawer_recounts_tenant_id_reopened_by FOREIGN KEY (tenant_id, reopened_by)
        REFERENCES users (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_drawer_recounts_tenant_id_reopen_approved_by
        FOREIGN KEY (tenant_id, reopen_approved_by)
        REFERENCES users (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT ck_drawer_recounts_counted CHECK (counted >= 0),
    CONSTRAINT ck_drawer_recounts_reopened_at CHECK (reopened_at >= closed_at),
    CONSTRAINT ck_drawer_recounts_reason CHECK (length(btrim(reason)) BETWEEN 1 AND 200)
);

CREATE TRIGGER trg_drawer_recounts_set_updated_at
    BEFORE UPDATE ON drawer_recounts
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE INDEX ix_drawer_recounts_tenant_id_drawer_session_id_reopened_at
    ON drawer_recounts (tenant_id, drawer_session_id, reopened_at);
CREATE INDEX ix_drawer_recounts_tenant_id_closed_by ON drawer_recounts (tenant_id, closed_by);
CREATE INDEX ix_drawer_recounts_tenant_id_close_approved_by
    ON drawer_recounts (tenant_id, close_approved_by);
CREATE INDEX ix_drawer_recounts_tenant_id_reopened_by ON drawer_recounts (tenant_id, reopened_by);
CREATE INDEX ix_drawer_recounts_tenant_id_reopen_approved_by
    ON drawer_recounts (tenant_id, reopen_approved_by);

CALL isolate_tenant_rows('drawer_recounts');

DO
$$
BEGIN
    EXECUTE format('REVOKE DELETE ON drawer_recounts FROM %I', '${runtime_role}');
END
$$;

-- Someone who is no manager asks one to approve it at the till.
ALTER TABLE staff_approvals DROP CONSTRAINT ck_staff_approvals_action;
ALTER TABLE staff_approvals ADD CONSTRAINT ck_staff_approvals_action CHECK (action IN (
    'CANCEL_ORDER', 'DISCOUNT', 'CASH_DRAWER', 'CLOSE_DRAWER', 'REOPEN_DRAWER')) NOT VALID;
