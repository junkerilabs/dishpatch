-- Discounts that come off an order by themselves, without a code: an amount or a percent off chosen
-- dishes or the whole order, a free item, and buy some get some. Each can ask for a spend and run on
-- some days, hours and dates, at some locations, on the website, at the till or both.
CREATE TABLE automatic_discounts (
    id               uuid        NOT NULL,
    tenant_id        uuid        NOT NULL,
    -- What guests read on their order.
    name             text        NOT NULL,
    type             text        NOT NULL,
    percent_off      numeric(5, 2),
    amount_off       numeric(12, 2),
    free_item_id     uuid,
    minimum_spend    numeric(12, 2),
    maximum_discount numeric(12, 2),
    buy_quantity     integer,
    get_quantity     integer,
    -- BUY_X_GET_Y: how often one order gets it; empty for as often as it fits.
    max_per_order    integer,
    -- On the location's clock. Days are ISO numbers, 1 for Monday; empty for every day. Hours that
    -- end before they start run past midnight and belong to the day they start on.
    days_of_week     smallint[],
    starts_at        time,
    ends_at          time,
    starts_on        date,
    ends_on          date,
    on_website       boolean     NOT NULL,
    on_till          boolean     NOT NULL,
    -- Since when it is as it is: a later change is not for what was ordered before.
    active_since     timestamptz NOT NULL,
    archived_at      timestamptz,
    created_at       timestamptz NOT NULL DEFAULT now(),
    updated_at       timestamptz NOT NULL DEFAULT now(),
    version          bigint      NOT NULL DEFAULT 0,
    CONSTRAINT pk_automatic_discounts PRIMARY KEY (id),
    CONSTRAINT uq_automatic_discounts_tenant_id_id UNIQUE (tenant_id, id),
    CONSTRAINT fk_automatic_discounts_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE RESTRICT,
    CONSTRAINT fk_automatic_discounts_tenant_id_free_item_id FOREIGN KEY (tenant_id, free_item_id)
        REFERENCES menu_items (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT ck_automatic_discounts_name CHECK (length(btrim(name)) BETWEEN 1 AND 60),
    CONSTRAINT ck_automatic_discounts_terms CHECK (
        CASE type
            WHEN 'PERCENT_OFF' THEN percent_off IS NOT NULL
                AND num_nonnulls(amount_off, free_item_id, buy_quantity, get_quantity,
                                 max_per_order) = 0
            WHEN 'AMOUNT_OFF' THEN amount_off IS NOT NULL
                AND num_nonnulls(percent_off, free_item_id, maximum_discount, buy_quantity,
                                 get_quantity, max_per_order) = 0
            WHEN 'FREE_ITEM' THEN free_item_id IS NOT NULL
                AND num_nonnulls(percent_off, amount_off, maximum_discount, buy_quantity,
                                 get_quantity, max_per_order) = 0
            WHEN 'BUY_X_GET_Y' THEN num_nonnulls(buy_quantity, get_quantity) = 2
                AND num_nonnulls(percent_off, amount_off) = 1
                AND num_nonnulls(free_item_id, minimum_spend, maximum_discount) = 0
            ELSE false
        END
    ),
    CONSTRAINT ck_automatic_discounts_amounts CHECK (
        percent_off > 0 AND percent_off <= 100 AND amount_off > 0 AND minimum_spend > 0
        AND maximum_discount > 0
    ),
    CONSTRAINT ck_automatic_discounts_quantities CHECK (
        buy_quantity BETWEEN 1 AND 50 AND get_quantity BETWEEN 1 AND 50 AND max_per_order >= 1
    ),
    CONSTRAINT ck_automatic_discounts_days_of_week CHECK (
        cardinality(days_of_week) BETWEEN 1 AND 7
        AND days_of_week <@ ARRAY[1, 2, 3, 4, 5, 6, 7]::smallint[]
    ),
    CONSTRAINT ck_automatic_discounts_hours CHECK (
        num_nonnulls(starts_at, ends_at) IN (0, 2) AND starts_at <> ends_at
    ),
    CONSTRAINT ck_automatic_discounts_dates CHECK (ends_on >= starts_on),
    CONSTRAINT ck_automatic_discounts_places CHECK (on_website OR on_till),
    CONSTRAINT ck_automatic_discounts_version CHECK (version >= 0)
);

CREATE TRIGGER trg_automatic_discounts_set_updated_at
    BEFORE UPDATE ON automatic_discounts
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE INDEX ix_automatic_discounts_tenant_id_free_item_id
    ON automatic_discounts (tenant_id, free_item_id);

CALL isolate_tenant_rows('automatic_discounts');

-- Where a discount runs and which dishes it is for. ITEM and CATEGORY are what comes off, or what is
-- bought for BUY_X_GET_Y, whose cheaper dishes are GET_ITEM and GET_CATEGORY; without those they are
-- the same as the bought ones. A kind without rows leaves it open. Dishes are archived and not
-- deleted, and a discount never grows to the whole menu because one of its dishes went away.
CREATE TABLE automatic_discount_targets (
    id          uuid        NOT NULL,
    tenant_id   uuid        NOT NULL,
    discount_id uuid        NOT NULL,
    kind        text        NOT NULL,
    location_id uuid,
    item_id     uuid,
    category_id uuid,
    created_at  timestamptz NOT NULL DEFAULT now(),
    updated_at  timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT pk_automatic_discount_targets PRIMARY KEY (id),
    CONSTRAINT fk_automatic_discount_targets_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE RESTRICT,
    CONSTRAINT fk_automatic_discount_targets_tenant_id_discount_id
        FOREIGN KEY (tenant_id, discount_id)
        REFERENCES automatic_discounts (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT fk_automatic_discount_targets_tenant_id_location_id
        FOREIGN KEY (tenant_id, location_id)
        REFERENCES locations (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_automatic_discount_targets_tenant_id_item_id FOREIGN KEY (tenant_id, item_id)
        REFERENCES menu_items (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_automatic_discount_targets_tenant_id_category_id
        FOREIGN KEY (tenant_id, category_id)
        REFERENCES menu_categories (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT uq_automatic_discount_targets_tenant_id_discount_id_target
        UNIQUE NULLS NOT DISTINCT
        (tenant_id, discount_id, kind, location_id, item_id, category_id),
    CONSTRAINT ck_automatic_discount_targets_kind CHECK (
        num_nonnulls(location_id, item_id, category_id) = 1
        AND CASE kind
            WHEN 'LOCATION' THEN location_id IS NOT NULL
            WHEN 'ITEM' THEN item_id IS NOT NULL
            WHEN 'GET_ITEM' THEN item_id IS NOT NULL
            WHEN 'CATEGORY' THEN category_id IS NOT NULL
            WHEN 'GET_CATEGORY' THEN category_id IS NOT NULL
            ELSE false
        END
    )
);

CREATE TRIGGER trg_automatic_discount_targets_set_updated_at
    BEFORE UPDATE ON automatic_discount_targets
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE INDEX ix_automatic_discount_targets_tenant_id_location_id
    ON automatic_discount_targets (tenant_id, location_id);
CREATE INDEX ix_automatic_discount_targets_tenant_id_item_id
    ON automatic_discount_targets (tenant_id, item_id);
CREATE INDEX ix_automatic_discount_targets_tenant_id_category_id
    ON automatic_discount_targets (tenant_id, category_id);

CALL isolate_tenant_rows('automatic_discount_targets');

-- What an order got, by name and amount, with the terms of then: an order whose dishes change is
-- worked out again with them. Empty for none. The amounts are parts of the order's discount and lie
-- on its lines.
ALTER TABLE orders ADD COLUMN automatic_discounts jsonb;
ALTER TABLE orders ADD CONSTRAINT ck_orders_automatic_discounts
    CHECK (jsonb_typeof(automatic_discounts) = 'array') NOT VALID;

-- automatic_discount_name is empty for the line's part of a discount on the whole order.
-- ordered_at is empty for a line that came with the order; raised_at says when staff asked for more
-- of it than the ordered_units of before.
ALTER TABLE order_items
    ADD COLUMN automatic_discount numeric(12, 2) NOT NULL DEFAULT 0,
    ADD COLUMN automatic_discount_units integer NOT NULL DEFAULT 0,
    ADD COLUMN automatic_discount_name text,
    ADD COLUMN ordered_at timestamptz,
    ADD COLUMN ordered_units integer,
    ADD COLUMN raised_at timestamptz;
ALTER TABLE order_items ADD CONSTRAINT ck_order_items_automatic_discount CHECK (
    automatic_discount >= 0
    AND automatic_discount + coalesce(staff_discount, 0) <= line_total
    AND automatic_discount_units BETWEEN 0 AND quantity) NOT VALID;
ALTER TABLE order_items ADD CONSTRAINT ck_order_items_raised CHECK (
    num_nonnulls(ordered_units, raised_at) IN (0, 2) AND ordered_units > 0) NOT VALID;
