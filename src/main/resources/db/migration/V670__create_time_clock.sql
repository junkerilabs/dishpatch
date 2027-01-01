-- KAN-495: when people work, as they clock in and out on a till, and what a manager corrects.
--
-- A time entry is one shift: from clocking in to clocking out. What is missing stays missing: a
-- shift without an end is shown to a manager and never given one. These are records of work, which
-- the restaurant has to keep, so nothing cascades into them and none is deleted.
CREATE TABLE time_entries (
    id              uuid        NOT NULL,
    tenant_id       uuid        NOT NULL,
    location_id     uuid        NOT NULL,
    user_id         uuid        NOT NULL,
    -- The name when the shift began: the account may be renamed or erased later.
    person_name     text        NOT NULL,
    clocked_in_at   timestamptz,
    clocked_out_at  timestamptz,
    -- The earliest time known, which says on which day and in which week the shift counts.
    started_at      timestamptz NOT NULL,
    -- The person began another shift and never ended this one.
    left_open       boolean     NOT NULL DEFAULT false,
    -- A till sent something late that fits nothing in the shift. Cleared when a manager corrects it.
    unmatched_punch boolean     NOT NULL DEFAULT false,
    removed_at      timestamptz,
    created_at      timestamptz NOT NULL DEFAULT now(),
    updated_at      timestamptz NOT NULL DEFAULT now(),
    version         bigint      NOT NULL DEFAULT 0,
    CONSTRAINT pk_time_entries PRIMARY KEY (id),
    CONSTRAINT uq_time_entries_tenant_id_id UNIQUE (tenant_id, id),
    CONSTRAINT fk_time_entries_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE RESTRICT,
    CONSTRAINT fk_time_entries_tenant_id_location_id FOREIGN KEY (tenant_id, location_id)
        REFERENCES locations (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_time_entries_tenant_id_user_id FOREIGN KEY (tenant_id, user_id)
        REFERENCES users (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT ck_time_entries_times CHECK (clocked_out_at >= clocked_in_at),
    CONSTRAINT ck_time_entries_started_at
        CHECK (started_at IS NOT DISTINCT FROM coalesce(clocked_in_at, clocked_out_at)),
    CONSTRAINT ck_time_entries_left_open CHECK (NOT left_open OR clocked_out_at IS NULL)
);

CREATE TRIGGER trg_time_entries_set_updated_at
    BEFORE UPDATE ON time_entries
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

-- Nobody is on the clock twice, whichever tills they use at the same moment.
CREATE UNIQUE INDEX uq_time_entries_tenant_id_user_id_open ON time_entries (tenant_id, user_id)
    WHERE clocked_out_at IS NULL AND NOT left_open AND removed_at IS NULL;

-- A location's week, a person's last shifts, and the foreign keys.
CREATE INDEX ix_time_entries_tenant_id_location_id_started_at
    ON time_entries (tenant_id, location_id, started_at);
CREATE INDEX ix_time_entries_tenant_id_user_id_started_at
    ON time_entries (tenant_id, user_id, started_at);

CALL isolate_tenant_rows('time_entries');

-- A break in a shift. One without an end lasts until the person comes back or clocks out.
CREATE TABLE time_breaks (
    id            uuid        NOT NULL,
    tenant_id     uuid        NOT NULL,
    time_entry_id uuid        NOT NULL,
    paid          boolean     NOT NULL,
    started_at    timestamptz NOT NULL,
    ended_at      timestamptz,
    created_at    timestamptz NOT NULL DEFAULT now(),
    updated_at    timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT pk_time_breaks PRIMARY KEY (id),
    CONSTRAINT fk_time_breaks_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE RESTRICT,
    CONSTRAINT fk_time_breaks_tenant_id_time_entry_id FOREIGN KEY (tenant_id, time_entry_id)
        REFERENCES time_entries (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT ck_time_breaks_times CHECK (ended_at >= started_at)
);

CREATE TRIGGER trg_time_breaks_set_updated_at
    BEFORE UPDATE ON time_breaks
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE INDEX ix_time_breaks_tenant_id_time_entry_id ON time_breaks (tenant_id, time_entry_id);

CALL isolate_tenant_rows('time_breaks');

-- What people pressed, as it was pressed. A till names each one, so one that is sent again counts
-- once. received_at is later than punched_at for one that a till kept while it had no connection.
CREATE TABLE time_punches (
    id            uuid        NOT NULL,
    tenant_id     uuid        NOT NULL,
    time_entry_id uuid        NOT NULL,
    till_punch_id uuid        NOT NULL,
    device_id     uuid        NOT NULL,
    kind          text        NOT NULL,
    punched_at    timestamptz NOT NULL,
    received_at   timestamptz NOT NULL,
    offline       boolean     NOT NULL,
    matched       boolean     NOT NULL,
    created_at    timestamptz NOT NULL DEFAULT now(),
    updated_at    timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT pk_time_punches PRIMARY KEY (id),
    CONSTRAINT uq_time_punches_tenant_id_till_punch_id UNIQUE (tenant_id, till_punch_id),
    CONSTRAINT fk_time_punches_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE RESTRICT,
    CONSTRAINT fk_time_punches_tenant_id_time_entry_id FOREIGN KEY (tenant_id, time_entry_id)
        REFERENCES time_entries (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_time_punches_tenant_id_device_id FOREIGN KEY (tenant_id, device_id)
        REFERENCES devices (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT ck_time_punches_kind CHECK (kind IN (
        'CLOCK_IN', 'CLOCK_OUT', 'START_PAID_BREAK', 'START_UNPAID_BREAK', 'END_BREAK')),
    CONSTRAINT ck_time_punches_received_at CHECK (received_at >= punched_at)
);

CREATE TRIGGER trg_time_punches_set_updated_at
    BEFORE UPDATE ON time_punches
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE INDEX ix_time_punches_tenant_id_time_entry_id ON time_punches (tenant_id, time_entry_id);
CREATE INDEX ix_time_punches_tenant_id_device_id ON time_punches (tenant_id, device_id);

CALL isolate_tenant_rows('time_punches');

-- What a manager or an owner corrected: the times before and after, who did it and why.
CREATE TABLE time_entry_changes (
    id            uuid        NOT NULL,
    tenant_id     uuid        NOT NULL,
    time_entry_id uuid        NOT NULL,
    kind          text        NOT NULL,
    changed_by    uuid        NOT NULL,
    changed_at    timestamptz NOT NULL,
    reason        text        NOT NULL,
    times_before  jsonb,
    times_after   jsonb,
    created_at    timestamptz NOT NULL DEFAULT now(),
    updated_at    timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT pk_time_entry_changes PRIMARY KEY (id),
    CONSTRAINT fk_time_entry_changes_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE RESTRICT,
    CONSTRAINT fk_time_entry_changes_tenant_id_time_entry_id
        FOREIGN KEY (tenant_id, time_entry_id)
        REFERENCES time_entries (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_time_entry_changes_tenant_id_changed_by FOREIGN KEY (tenant_id, changed_by)
        REFERENCES users (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT ck_time_entry_changes_kind CHECK (kind IN ('ADDED', 'CHANGED', 'REMOVED')),
    CONSTRAINT ck_time_entry_changes_times CHECK (
        (times_before IS NULL) = (kind = 'ADDED') AND (times_after IS NULL) = (kind = 'REMOVED')
        AND jsonb_typeof(coalesce(times_before, '{}')) = 'object'
        AND jsonb_typeof(coalesce(times_after, '{}')) = 'object'),
    CONSTRAINT ck_time_entry_changes_reason CHECK (length(btrim(reason)) BETWEEN 1 AND 200)
);

CREATE TRIGGER trg_time_entry_changes_set_updated_at
    BEFORE UPDATE ON time_entry_changes
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE INDEX ix_time_entry_changes_tenant_id_time_entry_id
    ON time_entry_changes (tenant_id, time_entry_id);
CREATE INDEX ix_time_entry_changes_tenant_id_changed_by
    ON time_entry_changes (tenant_id, changed_by);

CALL isolate_tenant_rows('time_entry_changes');

-- How a location counts a week. One without a row starts on Monday, with overtime after 40 hours.
CREATE TABLE time_clock_settings (
    id                   uuid        NOT NULL,
    tenant_id            uuid        NOT NULL,
    location_id          uuid        NOT NULL,
    week_starts_on       text        NOT NULL,
    overtime_after_hours integer,
    paid_breaks          boolean     NOT NULL,
    unpaid_breaks        boolean     NOT NULL,
    created_at           timestamptz NOT NULL DEFAULT now(),
    updated_at           timestamptz NOT NULL DEFAULT now(),
    version              bigint      NOT NULL DEFAULT 0,
    CONSTRAINT pk_time_clock_settings PRIMARY KEY (id),
    CONSTRAINT uq_time_clock_settings_tenant_id_location_id UNIQUE (tenant_id, location_id),
    CONSTRAINT fk_time_clock_settings_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE CASCADE,
    CONSTRAINT fk_time_clock_settings_tenant_id_location_id FOREIGN KEY (tenant_id, location_id)
        REFERENCES locations (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT ck_time_clock_settings_week_starts_on CHECK (week_starts_on IN (
        'MONDAY', 'TUESDAY', 'WEDNESDAY', 'THURSDAY', 'FRIDAY', 'SATURDAY', 'SUNDAY')),
    CONSTRAINT ck_time_clock_settings_overtime_after_hours
        CHECK (overtime_after_hours BETWEEN 1 AND 168)
);

CREATE TRIGGER trg_time_clock_settings_set_updated_at
    BEFORE UPDATE ON time_clock_settings
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CALL isolate_tenant_rows('time_clock_settings');

-- time_breaks may be replaced by a correction, which keeps the old ones in time_entry_changes.
DO
$$
DECLARE
    kept text;
BEGIN
    FOREACH kept IN ARRAY ARRAY['time_entries', 'time_punches', 'time_entry_changes'] LOOP
        EXECUTE format('REVOKE DELETE ON %I FROM %I', kept, '${runtime_role}');
    END LOOP;
    FOREACH kept IN ARRAY ARRAY['time_punches', 'time_entry_changes'] LOOP
        EXECUTE format('REVOKE UPDATE ON %I FROM %I', kept, '${runtime_role}');
    END LOOP;
END
$$;
