-- Manager point adjustments that wait for an owner (KAN-261). A manager's adjustment larger than one
-- adjustment may be, or one that would take the points they added in the last 24 hours over their
-- daily total, is kept here instead of posted. An owner approves it, which posts the ledger row, or
-- declines it. why: OVER_ONE_ADJUSTMENT or OVER_DAILY_TOTAL. status: PENDING until an owner decides,
-- then APPROVED (with the ledger row it posted) or DECLINED; EXPIRED when nobody decided within 7
-- days. Points a request adds count toward its manager's daily total while it is PENDING or
-- APPROVED, by its created_at.
CREATE TABLE loyalty_pending_adjustments (
    id            uuid        NOT NULL,
    tenant_id     uuid        NOT NULL,
    member_id     uuid        NOT NULL,
    points        integer     NOT NULL,
    reason        text        NOT NULL,
    internal_note text,
    requested_by  uuid        NOT NULL,
    why           text        NOT NULL,
    status        text        NOT NULL DEFAULT 'PENDING',
    decided_by    uuid,
    decided_at    timestamptz,
    entry_id      uuid,
    created_at    timestamptz NOT NULL DEFAULT now(),
    updated_at    timestamptz NOT NULL DEFAULT now(),
    version       bigint      NOT NULL DEFAULT 0,
    CONSTRAINT pk_loyalty_pending_adjustments PRIMARY KEY (id),
    CONSTRAINT fk_loyalty_pending_adjustments_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE RESTRICT,
    CONSTRAINT fk_loyalty_pending_adjustments_tenant_id_member_id FOREIGN KEY (tenant_id, member_id)
        REFERENCES loyalty_members (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_loyalty_pending_adjustments_tenant_id_requested_by
        FOREIGN KEY (tenant_id, requested_by) REFERENCES users (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_loyalty_pending_adjustments_tenant_id_decided_by
        FOREIGN KEY (tenant_id, decided_by) REFERENCES users (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_loyalty_pending_adjustments_tenant_id_entry_id FOREIGN KEY (tenant_id, entry_id)
        REFERENCES loyalty_ledger_entries (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT ck_loyalty_pending_adjustments_points CHECK (points <> 0),
    CONSTRAINT ck_loyalty_pending_adjustments_reason CHECK (length(reason) BETWEEN 1 AND 255),
    CONSTRAINT ck_loyalty_pending_adjustments_internal_note CHECK (length(internal_note) <= 1000),
    CONSTRAINT ck_loyalty_pending_adjustments_why
        CHECK (why IN ('OVER_ONE_ADJUSTMENT', 'OVER_DAILY_TOTAL')),
    CONSTRAINT ck_loyalty_pending_adjustments_status
        CHECK (status IN ('PENDING', 'APPROVED', 'DECLINED', 'EXPIRED')),
    -- Decided once, at a time: by an owner, or by the nightly run when it expired. Only an
    -- approval posts a ledger row.
    CONSTRAINT ck_loyalty_pending_adjustments_decided CHECK (
        CASE
            WHEN status = 'PENDING' THEN decided_by IS NULL AND decided_at IS NULL
            WHEN status = 'EXPIRED' THEN decided_by IS NULL AND decided_at IS NOT NULL
            ELSE decided_by IS NOT NULL AND decided_at IS NOT NULL
        END
    ),
    CONSTRAINT ck_loyalty_pending_adjustments_entry_id
        CHECK ((status = 'APPROVED') = (entry_id IS NOT NULL)),
    CONSTRAINT ck_loyalty_pending_adjustments_version CHECK (version >= 0)
);

CREATE TRIGGER trg_loyalty_pending_adjustments_set_updated_at
    BEFORE UPDATE ON loyalty_pending_adjustments
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

-- Owners list what waits for them, oldest first; the nightly run finds what has waited too long.
CREATE INDEX ix_loyalty_pending_adjustments_tenant_id_status_created_at
    ON loyalty_pending_adjustments (tenant_id, status, created_at);
CREATE INDEX ix_loyalty_pending_adjustments_tenant_id_member_id
    ON loyalty_pending_adjustments (tenant_id, member_id);
-- Also adds up what a manager's requests reserve of their daily total.
CREATE INDEX ix_loyalty_pending_adjustments_tenant_id_requested_by_created_at
    ON loyalty_pending_adjustments (tenant_id, requested_by, created_at);
CREATE INDEX ix_loyalty_pending_adjustments_tenant_id_decided_by
    ON loyalty_pending_adjustments (tenant_id, decided_by);
CREATE INDEX ix_loyalty_pending_adjustments_tenant_id_entry_id
    ON loyalty_pending_adjustments (tenant_id, entry_id);

-- One row per member of staff who has adjusted points, locked while each of their adjustments is
-- checked, so two at once can't both fit under the daily total or both miss the volume alert.
CREATE TABLE loyalty_adjusters (
    id         uuid        NOT NULL,
    tenant_id  uuid        NOT NULL,
    staff_id   uuid        NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    version    bigint      NOT NULL DEFAULT 0,
    CONSTRAINT pk_loyalty_adjusters PRIMARY KEY (id),
    CONSTRAINT fk_loyalty_adjusters_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE RESTRICT,
    CONSTRAINT fk_loyalty_adjusters_tenant_id_staff_id FOREIGN KEY (tenant_id, staff_id)
        REFERENCES users (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT uq_loyalty_adjusters_tenant_id_staff_id UNIQUE (tenant_id, staff_id),
    CONSTRAINT ck_loyalty_adjusters_version CHECK (version >= 0)
);

CREATE TRIGGER trg_loyalty_adjusters_set_updated_at
    BEFORE UPDATE ON loyalty_adjusters
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

-- Adds up what a member of staff adjusted in the last 24 hours on every adjustment.
CREATE INDEX ix_loyalty_ledger_entries_tenant_id_created_by_created_at
    ON loyalty_ledger_entries (tenant_id, created_by, created_at);
