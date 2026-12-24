-- Catering (KAN-302). Which menu a category or an item is on. An item with no choice of its own
-- follows its category; everything already on a menu stays an everyday item.
ALTER TABLE menu_categories
    ADD COLUMN offered_for text NOT NULL DEFAULT 'EVERYDAY',
    ADD CONSTRAINT ck_menu_categories_offered_for
        CHECK (offered_for IN ('EVERYDAY', 'CATERING', 'BOTH'));

ALTER TABLE menu_items
    ADD COLUMN offered_for text,
    -- How many of the item one catering order may ask for. NULL means no limit of its own.
    ADD COLUMN catering_min_quantity integer,
    ADD COLUMN catering_max_quantity integer,
    ADD CONSTRAINT ck_menu_items_offered_for CHECK (offered_for IN ('EVERYDAY', 'CATERING', 'BOTH')),
    ADD CONSTRAINT ck_menu_items_catering_min_quantity
        CHECK (catering_min_quantity BETWEEN 1 AND 500),
    ADD CONSTRAINT ck_menu_items_catering_max_quantity
        CHECK (catering_max_quantity BETWEEN coalesce(catering_min_quantity, 1) AND 500);

-- What each location accepts as a catering order. A location with no row takes none.
CREATE TABLE catering_settings (
    id                  uuid           NOT NULL,
    tenant_id           uuid           NOT NULL,
    location_id         uuid           NOT NULL,
    enabled             boolean        NOT NULL,
    min_notice_days     integer        NOT NULL,
    days_ahead          integer        NOT NULL,
    preparation_minutes integer        NOT NULL,
    min_order_amount    numeric(12, 2) NOT NULL,
    max_order_amount    numeric(12, 2),
    max_orders_per_day  integer,
    -- The weekly windows orders are handed over in, as the application validates them.
    hours               jsonb          NOT NULL,
    created_at          timestamptz    NOT NULL DEFAULT now(),
    updated_at          timestamptz    NOT NULL DEFAULT now(),
    version             bigint         NOT NULL DEFAULT 0,
    CONSTRAINT pk_catering_settings PRIMARY KEY (id),
    CONSTRAINT fk_catering_settings_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE RESTRICT,
    CONSTRAINT fk_catering_settings_tenant_id_location_id FOREIGN KEY (tenant_id, location_id)
        REFERENCES locations (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT uq_catering_settings_tenant_id_location_id UNIQUE (tenant_id, location_id),
    CONSTRAINT ck_catering_settings_min_notice_days
        CHECK (min_notice_days BETWEEN 0 AND 60 AND min_notice_days <= days_ahead),
    CONSTRAINT ck_catering_settings_days_ahead CHECK (days_ahead BETWEEN 0 AND 365),
    CONSTRAINT ck_catering_settings_preparation_minutes
        CHECK (preparation_minutes BETWEEN 1 AND 1440),
    CONSTRAINT ck_catering_settings_min_order_amount CHECK (min_order_amount >= 0),
    CONSTRAINT ck_catering_settings_max_order_amount CHECK (max_order_amount >= min_order_amount),
    CONSTRAINT ck_catering_settings_max_orders_per_day CHECK (max_orders_per_day BETWEEN 1 AND 1000),
    CONSTRAINT ck_catering_settings_hours CHECK (jsonb_typeof(hours) = 'array'),
    CONSTRAINT ck_catering_settings_version CHECK (version >= 0)
);
CREATE TRIGGER trg_catering_settings_set_updated_at
    BEFORE UPDATE ON catering_settings
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();
