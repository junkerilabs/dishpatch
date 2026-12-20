-- Location tables (KAN-73): a restaurant's locations, their weekly hours and their special hours
-- for single dates. Delivery zones (KAN-79), announcements (KAN-78) and images (KAN-82) add their
-- own tables. Manager assignments wait for KAN-77, which the Dec 18 re-plan deferred.

-- One row per location. Pricing inputs (tax, fees, minimum orders) are typed numeric columns so the
-- database checks them; display and ordering options the UI reads as a whole are one validated JSON
-- document (settings). The point is set once the address is geocoded (KAN-147).
CREATE TABLE locations (
    id                           uuid                  NOT NULL,
    tenant_id                    uuid                  NOT NULL,
    slug                         text                  NOT NULL,
    name                         text                  NOT NULL,
    description                  text,
    address_line1                text                  NOT NULL,
    address_line2                text,
    city                         text                  NOT NULL,
    region                       text                  NOT NULL,
    postal_code                  text                  NOT NULL,
    country_code                 text                  NOT NULL,
    phone                        text                  NOT NULL,
    email                        text,
    point                        geometry(Point, 4326),
    -- IANA zone id, required with no default (BR-008). The application checks it is a known zone.
    time_zone                    text                  NOT NULL,
    currency                     text                  NOT NULL,
    order_prefix                 text                  NOT NULL,
    tax_rate                     numeric(6, 5)         NOT NULL DEFAULT 0,
    service_fee                  numeric(12, 2)        NOT NULL DEFAULT 0,
    delivery_fee                 numeric(12, 2)        NOT NULL DEFAULT 0,
    min_order_amount             numeric(12, 2)        NOT NULL DEFAULT 0,
    pickup_min_order_amount      numeric(12, 2),
    delivery_min_order_amount    numeric(12, 2),
    preparation_minutes          integer               NOT NULL DEFAULT 30,
    pickup_preparation_minutes   integer,
    delivery_preparation_minutes integer,
    last_order_buffer_minutes    integer               NOT NULL DEFAULT 30,
    accepts_pickup               boolean               NOT NULL DEFAULT true,
    accepts_delivery             boolean               NOT NULL DEFAULT false,
    accepting_orders             boolean               NOT NULL DEFAULT true,
    -- Replaces the legacy closed-for-today flag and its reset job: the closure simply ends (KAN-81).
    closed_until                 timestamptz,
    settings                     jsonb                 NOT NULL DEFAULT '{}',
    terms_of_service             text,
    privacy_policy               text,
    -- Set by Hibernate's soft delete when a location is archived; archived rows are left out of
    -- every entity query.
    archived_at                  timestamptz,
    created_at                   timestamptz           NOT NULL DEFAULT now(),
    updated_at                   timestamptz           NOT NULL DEFAULT now(),
    version                      bigint                NOT NULL DEFAULT 0,
    CONSTRAINT pk_locations PRIMARY KEY (id),
    -- Orders and payments will reference locations, so a tenant is never cascaded into them.
    CONSTRAINT fk_locations_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE RESTRICT,
    CONSTRAINT uq_locations_tenant_id_id UNIQUE (tenant_id, id),
    -- Archived slugs stay taken, so an old link never points at a different location.
    CONSTRAINT uq_locations_tenant_id_slug UNIQUE (tenant_id, slug),
    CONSTRAINT ck_locations_slug CHECK (slug ~ '^[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?$'),
    CONSTRAINT ck_locations_name CHECK (length(btrim(name)) BETWEEN 1 AND 200),
    CONSTRAINT ck_locations_description CHECK (length(description) <= 2000),
    CONSTRAINT ck_locations_address_line1 CHECK (length(btrim(address_line1)) BETWEEN 1 AND 200),
    CONSTRAINT ck_locations_address_line2 CHECK (length(address_line2) <= 200),
    CONSTRAINT ck_locations_city CHECK (length(btrim(city)) BETWEEN 1 AND 100),
    CONSTRAINT ck_locations_region CHECK (length(btrim(region)) BETWEEN 1 AND 100),
    CONSTRAINT ck_locations_postal_code CHECK (length(btrim(postal_code)) BETWEEN 1 AND 20),
    CONSTRAINT ck_locations_country_code CHECK (country_code ~ '^[A-Z]{2}$'),
    CONSTRAINT ck_locations_phone CHECK (phone ~ '^\+[1-9][0-9]{1,14}$'),
    CONSTRAINT ck_locations_email CHECK (
        email = lower(btrim(email)) AND length(email) BETWEEN 3 AND 254 AND position('@' IN email) > 1
    ),
    CONSTRAINT ck_locations_time_zone CHECK (length(time_zone) BETWEEN 1 AND 64),
    CONSTRAINT ck_locations_currency CHECK (currency ~ '^[A-Z]{3}$'),
    CONSTRAINT ck_locations_order_prefix CHECK (length(btrim(order_prefix)) BETWEEN 1 AND 20),
    CONSTRAINT ck_locations_tax_rate CHECK (tax_rate BETWEEN 0 AND 1),
    CONSTRAINT ck_locations_service_fee CHECK (service_fee >= 0),
    CONSTRAINT ck_locations_delivery_fee CHECK (delivery_fee >= 0),
    CONSTRAINT ck_locations_min_order_amount CHECK (min_order_amount >= 0),
    CONSTRAINT ck_locations_pickup_min_order_amount CHECK (pickup_min_order_amount >= 0),
    CONSTRAINT ck_locations_delivery_min_order_amount CHECK (delivery_min_order_amount >= 0),
    CONSTRAINT ck_locations_preparation_minutes CHECK (preparation_minutes BETWEEN 1 AND 1440),
    CONSTRAINT ck_locations_pickup_preparation_minutes
        CHECK (pickup_preparation_minutes BETWEEN 1 AND 1440),
    CONSTRAINT ck_locations_delivery_preparation_minutes
        CHECK (delivery_preparation_minutes BETWEEN 1 AND 1440),
    CONSTRAINT ck_locations_last_order_buffer_minutes CHECK (last_order_buffer_minutes BETWEEN 0 AND 240),
    CONSTRAINT ck_locations_settings CHECK (jsonb_typeof(settings) = 'object'),
    CONSTRAINT ck_locations_terms_of_service CHECK (length(terms_of_service) <= 100000),
    CONSTRAINT ck_locations_privacy_policy CHECK (length(privacy_policy) <= 100000),
    CONSTRAINT ck_locations_version CHECK (version >= 0)
);

CREATE TRIGGER trg_locations_set_updated_at
    BEFORE UPDATE ON locations
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

-- Public lists read a tenant's active locations in name order.
CREATE INDEX ix_locations_tenant_id_name ON locations (tenant_id, name) WHERE archived_at IS NULL;
-- Nearby searches and delivery checks (KAN-79) compare against the point.
CREATE INDEX ix_locations_point ON locations USING gist (point);

-- Weekly opening hours in the location's own time zone. A day with no row is closed (BR-009). A day
-- may have more than one window (a lunch break). A close time at or before the open time runs past
-- midnight and belongs to the day it started on (BR-020); 00:00 as a close time is the end of the
-- day (BR-021), and 00:00 to 00:00 is open all day.
CREATE TABLE location_hours (
    id          uuid        NOT NULL,
    tenant_id   uuid        NOT NULL,
    location_id uuid        NOT NULL,
    day_of_week text        NOT NULL,
    opens_at    time        NOT NULL,
    closes_at   time        NOT NULL,
    created_at  timestamptz NOT NULL DEFAULT now(),
    updated_at  timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT pk_location_hours PRIMARY KEY (id),
    CONSTRAINT fk_location_hours_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE RESTRICT,
    CONSTRAINT fk_location_hours_tenant_id_location_id FOREIGN KEY (tenant_id, location_id)
        REFERENCES locations (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT uq_location_hours_location_id_day_of_week_opens_at
        UNIQUE (tenant_id, location_id, day_of_week, opens_at),
    CONSTRAINT ck_location_hours_day_of_week CHECK (
        day_of_week IN ('MONDAY', 'TUESDAY', 'WEDNESDAY', 'THURSDAY', 'FRIDAY', 'SATURDAY', 'SUNDAY')
    ),
    CONSTRAINT ck_location_hours_window CHECK (opens_at <> closes_at OR opens_at = time '00:00')
);

CREATE TRIGGER trg_location_hours_set_updated_at
    BEFORE UPDATE ON location_hours
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

-- Hours for one date that replace the weekly hours on that date: a holiday closure or different
-- times. Closed rows have no times; open rows have both.
CREATE TABLE location_special_hours (
    id          uuid        NOT NULL,
    tenant_id   uuid        NOT NULL,
    location_id uuid        NOT NULL,
    on_date     date        NOT NULL,
    opens_at    time,
    closes_at   time,
    note        text,
    created_at  timestamptz NOT NULL DEFAULT now(),
    updated_at  timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT pk_location_special_hours PRIMARY KEY (id),
    CONSTRAINT fk_location_special_hours_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE RESTRICT,
    CONSTRAINT fk_location_special_hours_tenant_id_location_id FOREIGN KEY (tenant_id, location_id)
        REFERENCES locations (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT uq_location_special_hours_location_id_on_date UNIQUE (tenant_id, location_id, on_date),
    CONSTRAINT ck_location_special_hours_times CHECK ((opens_at IS NULL) = (closes_at IS NULL)),
    CONSTRAINT ck_location_special_hours_window
        CHECK (opens_at <> closes_at OR opens_at = time '00:00'),
    CONSTRAINT ck_location_special_hours_note CHECK (length(note) <= 200)
);

CREATE TRIGGER trg_location_special_hours_set_updated_at
    BEFORE UPDATE ON location_special_hours
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();
