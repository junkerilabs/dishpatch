-- KAN-439: while a restaurant also rings its orders up on a till that is not ours, a paired program
-- puts each of our orders into it. This keeps how far each order came, so that one which didn't get
-- there waits for a person instead of being forgotten. An order without a row still has to go in.
CREATE TABLE other_till_entries (
    id            uuid        NOT NULL,
    tenant_id     uuid        NOT NULL,
    location_id   uuid        NOT NULL,
    order_id      uuid        NOT NULL,
    -- What the program said last. Empty when a person answered for an order it never spoke of.
    state         text,
    other_number  text,
    reason        text,
    -- The order's version as the program had read it; a later one is news for the program.
    order_version bigint,
    reported_at   timestamptz,
    -- What a person decided since then, and who, or nobody when it was pressed beside that till.
    answer        text,
    answered_by   uuid,
    answered_at   timestamptz,
    created_at    timestamptz NOT NULL DEFAULT now(),
    updated_at    timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT pk_other_till_entries PRIMARY KEY (id),
    CONSTRAINT uq_other_till_entries_tenant_id_order_id UNIQUE (tenant_id, order_id),
    CONSTRAINT fk_other_till_entries_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE CASCADE,
    CONSTRAINT fk_other_till_entries_tenant_id_location_id FOREIGN KEY (tenant_id, location_id)
        REFERENCES locations (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT fk_other_till_entries_tenant_id_order_id FOREIGN KEY (tenant_id, order_id)
        REFERENCES orders (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT fk_other_till_entries_tenant_id_answered_by FOREIGN KEY (tenant_id, answered_by)
        REFERENCES users (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT ck_other_till_entries_state CHECK (state IN ('IN', 'FAILED', 'HELD', 'FOLLOW_UP')),
    CONSTRAINT ck_other_till_entries_reported CHECK (
        (state IS NULL) = (reported_at IS NULL) AND (state IS NULL) = (order_version IS NULL)),
    CONSTRAINT ck_other_till_entries_other_number CHECK (length(other_number) BETWEEN 1 AND 40),
    CONSTRAINT ck_other_till_entries_reason CHECK (length(reason) BETWEEN 1 AND 300),
    CONSTRAINT ck_other_till_entries_answer CHECK (answer IN ('SEND', 'RANG_IN')),
    CONSTRAINT ck_other_till_entries_answered CHECK (
        (answer IS NULL) = (answered_at IS NULL) AND (answer IS NOT NULL OR answered_by IS NULL)),
    CONSTRAINT ck_other_till_entries_known CHECK (state IS NOT NULL OR answer IS NOT NULL)
);

CREATE TRIGGER trg_other_till_entries_set_updated_at
    BEFORE UPDATE ON other_till_entries
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

-- The foreign keys.
CREATE INDEX ix_other_till_entries_tenant_id_location_id
    ON other_till_entries (tenant_id, location_id);
CREATE INDEX ix_other_till_entries_tenant_id_answered_by
    ON other_till_entries (tenant_id, answered_by);

CALL isolate_tenant_rows('other_till_entries');

-- KAN-440: the paired programs say that they run, and what keeps them from working. Empty until the
-- first time, and for tills and kitchen screens.
ALTER TABLE devices
    ADD COLUMN checked_in_at timestamptz,
    -- The first time. A program that came as an update of one paired as a till starts here.
    ADD COLUMN linked_at timestamptz,
    ADD COLUMN problem text,
    ADD COLUMN problem_since timestamptz,
    -- When the owners were last emailed about it.
    ADD COLUMN warned_at timestamptz,
    ADD CONSTRAINT ck_devices_problem CHECK (
        (problem IS NULL) = (problem_since IS NULL) AND length(problem) <= 200) NOT VALID;
