-- When each location takes reservations and how many guests it seats at once (KAN-299). Guests book
-- by party size: there is no table list, so guest_limit caps the guests booked at the same time. A
-- location with no row has reservations off.
CREATE TABLE reservation_settings (
    id                 uuid        NOT NULL,
    tenant_id          uuid        NOT NULL,
    location_id        uuid        NOT NULL,
    enabled            boolean     NOT NULL DEFAULT false,
    slot_minutes       integer     NOT NULL,
    stay_minutes       integer     NOT NULL,
    min_party_size     integer     NOT NULL,
    max_party_size     integer     NOT NULL,
    guest_limit        integer     NOT NULL,
    min_notice_minutes integer     NOT NULL,
    max_days_ahead     integer     NOT NULL,
    created_at         timestamptz NOT NULL DEFAULT now(),
    updated_at         timestamptz NOT NULL DEFAULT now(),
    version            bigint      NOT NULL DEFAULT 0,
    CONSTRAINT pk_reservation_settings PRIMARY KEY (id),
    CONSTRAINT fk_reservation_settings_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE RESTRICT,
    CONSTRAINT fk_reservation_settings_tenant_id_location_id FOREIGN KEY (tenant_id, location_id)
        REFERENCES locations (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT uq_reservation_settings_tenant_id_id UNIQUE (tenant_id, id),
    CONSTRAINT uq_reservation_settings_tenant_id_location_id UNIQUE (tenant_id, location_id),
    CONSTRAINT ck_reservation_settings_slot_minutes CHECK (slot_minutes IN (15, 30, 60)),
    CONSTRAINT ck_reservation_settings_stay_minutes CHECK (stay_minutes BETWEEN 15 AND 480),
    CONSTRAINT ck_reservation_settings_party_size
        CHECK (min_party_size >= 1 AND max_party_size BETWEEN min_party_size AND 100),
    CONSTRAINT ck_reservation_settings_guest_limit CHECK (guest_limit BETWEEN 0 AND 5000),
    CONSTRAINT ck_reservation_settings_enabled CHECK (NOT enabled OR guest_limit >= max_party_size),
    CONSTRAINT ck_reservation_settings_min_notice_minutes
        CHECK (min_notice_minutes BETWEEN 0 AND 20160),
    CONSTRAINT ck_reservation_settings_max_days_ahead CHECK (max_days_ahead BETWEEN 0 AND 365)
);

CREATE TRIGGER trg_reservation_settings_set_updated_at
    BEFORE UPDATE ON reservation_settings
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

-- The local times booked parties are seated each day. A last seating earlier than the first runs
-- past midnight, as opening hours do.
CREATE TABLE reservation_hours (
    id               uuid        NOT NULL,
    tenant_id        uuid        NOT NULL,
    settings_id      uuid        NOT NULL,
    day_of_week      text        NOT NULL,
    first_seating_at time        NOT NULL,
    last_seating_at  time        NOT NULL,
    created_at       timestamptz NOT NULL DEFAULT now(),
    updated_at       timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT pk_reservation_hours PRIMARY KEY (id),
    CONSTRAINT fk_reservation_hours_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE RESTRICT,
    CONSTRAINT fk_reservation_hours_tenant_id_settings_id FOREIGN KEY (tenant_id, settings_id)
        REFERENCES reservation_settings (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT uq_reservation_hours_settings_id_day_of_week_seatings
        UNIQUE (tenant_id, settings_id, day_of_week, first_seating_at, last_seating_at),
    CONSTRAINT ck_reservation_hours_day_of_week CHECK (
        day_of_week IN ('MONDAY', 'TUESDAY', 'WEDNESDAY', 'THURSDAY', 'FRIDAY', 'SATURDAY', 'SUNDAY')
    )
);

CREATE TRIGGER trg_reservation_hours_set_updated_at
    BEFORE UPDATE ON reservation_hours
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

-- Times a location takes no reservations for, such as a holiday or a private event.
CREATE TABLE reservation_blocks (
    id          uuid        NOT NULL,
    tenant_id   uuid        NOT NULL,
    location_id uuid        NOT NULL,
    starts_at   timestamptz NOT NULL,
    ends_at     timestamptz NOT NULL,
    reason      text,
    created_at  timestamptz NOT NULL DEFAULT now(),
    updated_at  timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT pk_reservation_blocks PRIMARY KEY (id),
    CONSTRAINT fk_reservation_blocks_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE RESTRICT,
    CONSTRAINT fk_reservation_blocks_tenant_id_location_id FOREIGN KEY (tenant_id, location_id)
        REFERENCES locations (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT ck_reservation_blocks_times CHECK (ends_at > starts_at),
    CONSTRAINT ck_reservation_blocks_reason CHECK (length(reason) <= 200)
);

CREATE TRIGGER trg_reservation_blocks_set_updated_at
    BEFORE UPDATE ON reservation_blocks
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

-- A location's blocks that are not over yet; also serves the foreign key.
CREATE INDEX ix_reservation_blocks_tenant_id_location_id_ends_at
    ON reservation_blocks (tenant_id, location_id, ends_at);
