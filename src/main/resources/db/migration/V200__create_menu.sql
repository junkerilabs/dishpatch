-- Menu tables (KAN-85). A brand can run one menu across its locations, a menu per location, or a
-- mix (product owner, Dec 19): categories, items and modifier groups have an optional location_id,
-- where NULL means brand-wide (BR-010 keeps brand-wide categories). A location changes the price or
-- availability of a brand-wide item through menu_item_location_overrides, without copying the item.
--
-- Prices are numeric(12,2) in the currency of the location the item is sold at.
--
-- Archived rows are kept so past orders keep valid references (orders store their own price
-- snapshots). An archived row has no sort position. Sort positions are unique per parent among
-- active rows; the constraints are deferred to the end of the transaction so a reorder can swap
-- positions in one transaction. location_key stands for the location in those constraints, with a
-- fixed id for brand-wide rows, so brand-wide rows are unique among themselves too.

CREATE TABLE menu_categories (
    id           uuid        NOT NULL,
    tenant_id    uuid        NOT NULL,
    location_id  uuid,
    location_key uuid        NOT NULL
        GENERATED ALWAYS AS (coalesce(location_id, '00000000-0000-0000-0000-000000000000')) STORED,
    name         text        NOT NULL,
    description  text,
    sort_order   integer,
    archived_at  timestamptz,
    created_at   timestamptz NOT NULL DEFAULT now(),
    updated_at   timestamptz NOT NULL DEFAULT now(),
    version      bigint      NOT NULL DEFAULT 0,
    CONSTRAINT pk_menu_categories PRIMARY KEY (id),
    CONSTRAINT fk_menu_categories_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE RESTRICT,
    CONSTRAINT fk_menu_categories_tenant_id_location_id FOREIGN KEY (tenant_id, location_id)
        REFERENCES locations (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT uq_menu_categories_tenant_id_id UNIQUE (tenant_id, id),
    CONSTRAINT uq_menu_categories_tenant_id_location_key_sort_order
        UNIQUE (tenant_id, location_key, sort_order) DEFERRABLE INITIALLY DEFERRED,
    CONSTRAINT ck_menu_categories_name CHECK (length(btrim(name)) BETWEEN 1 AND 100),
    CONSTRAINT ck_menu_categories_description CHECK (length(description) <= 500),
    CONSTRAINT ck_menu_categories_sort_order CHECK (
        sort_order >= 0 AND (archived_at IS NULL) = (sort_order IS NOT NULL)
    ),
    CONSTRAINT ck_menu_categories_version CHECK (version >= 0)
);

CREATE TRIGGER trg_menu_categories_set_updated_at
    BEFORE UPDATE ON menu_categories
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE INDEX ix_menu_categories_tenant_id_location_id ON menu_categories (tenant_id, location_id);

CREATE TABLE menu_items (
    id             uuid          NOT NULL,
    tenant_id      uuid          NOT NULL,
    category_id    uuid          NOT NULL,
    location_id    uuid,
    name           text          NOT NULL,
    description    text,
    price          numeric(12, 2) NOT NULL,
    tags           text[]        NOT NULL DEFAULT '{}',
    image_url      text,
    availability   text          NOT NULL DEFAULT 'AVAILABLE',
    -- With SOLD_OUT: when the item comes back by itself. NULL means until staff change it.
    sold_out_until timestamptz,
    sort_order     integer,
    archived_at    timestamptz,
    created_at     timestamptz   NOT NULL DEFAULT now(),
    updated_at     timestamptz   NOT NULL DEFAULT now(),
    version        bigint        NOT NULL DEFAULT 0,
    CONSTRAINT pk_menu_items PRIMARY KEY (id),
    CONSTRAINT fk_menu_items_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE RESTRICT,
    CONSTRAINT fk_menu_items_tenant_id_category_id FOREIGN KEY (tenant_id, category_id)
        REFERENCES menu_categories (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_menu_items_tenant_id_location_id FOREIGN KEY (tenant_id, location_id)
        REFERENCES locations (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT uq_menu_items_tenant_id_id UNIQUE (tenant_id, id),
    CONSTRAINT uq_menu_items_tenant_id_category_id_sort_order
        UNIQUE (tenant_id, category_id, sort_order) DEFERRABLE INITIALLY DEFERRED,
    CONSTRAINT ck_menu_items_name CHECK (length(btrim(name)) BETWEEN 1 AND 150),
    CONSTRAINT ck_menu_items_description CHECK (length(description) <= 1000),
    CONSTRAINT ck_menu_items_price CHECK (price >= 0),
    CONSTRAINT ck_menu_items_tags CHECK (cardinality(tags) <= 20),
    CONSTRAINT ck_menu_items_image_url CHECK (image_url ~ '^https://' AND length(image_url) <= 2048),
    CONSTRAINT ck_menu_items_availability CHECK (availability IN ('AVAILABLE', 'SOLD_OUT', 'HIDDEN')),
    CONSTRAINT ck_menu_items_sold_out_until CHECK (sold_out_until IS NULL OR availability = 'SOLD_OUT'),
    CONSTRAINT ck_menu_items_sort_order CHECK (
        sort_order >= 0 AND (archived_at IS NULL) = (sort_order IS NOT NULL)
    ),
    CONSTRAINT ck_menu_items_version CHECK (version >= 0)
);

CREATE TRIGGER trg_menu_items_set_updated_at
    BEFORE UPDATE ON menu_items
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

-- The public menu read loads a location's items and the brand-wide ones (KAN-86).
CREATE INDEX ix_menu_items_tenant_id_location_id ON menu_items (tenant_id, location_id);
CREATE INDEX ix_menu_items_tenant_id_category_id ON menu_items (tenant_id, category_id);

-- A location's own price or availability for a brand-wide item. NULL keeps the item's own value.
CREATE TABLE menu_item_location_overrides (
    id             uuid          NOT NULL,
    tenant_id      uuid          NOT NULL,
    item_id        uuid          NOT NULL,
    location_id    uuid          NOT NULL,
    price          numeric(12, 2),
    availability   text,
    sold_out_until timestamptz,
    created_at     timestamptz   NOT NULL DEFAULT now(),
    updated_at     timestamptz   NOT NULL DEFAULT now(),
    version        bigint        NOT NULL DEFAULT 0,
    CONSTRAINT pk_menu_item_location_overrides PRIMARY KEY (id),
    CONSTRAINT fk_menu_item_location_overrides_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE RESTRICT,
    CONSTRAINT fk_menu_item_location_overrides_tenant_id_item_id FOREIGN KEY (tenant_id, item_id)
        REFERENCES menu_items (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT fk_menu_item_location_overrides_tenant_id_location_id
        FOREIGN KEY (tenant_id, location_id) REFERENCES locations (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT uq_menu_item_location_overrides_tenant_id_item_id_location_id
        UNIQUE (tenant_id, item_id, location_id),
    CONSTRAINT ck_menu_item_location_overrides_price CHECK (price >= 0),
    CONSTRAINT ck_menu_item_location_overrides_availability
        CHECK (availability IN ('AVAILABLE', 'SOLD_OUT', 'HIDDEN')),
    CONSTRAINT ck_menu_item_location_overrides_sold_out_until
        CHECK (sold_out_until IS NULL OR availability = 'SOLD_OUT'),
    CONSTRAINT ck_menu_item_location_overrides_version CHECK (version >= 0)
);

CREATE TRIGGER trg_menu_item_location_overrides_set_updated_at
    BEFORE UPDATE ON menu_item_location_overrides
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE INDEX ix_menu_item_location_overrides_tenant_id_location_id
    ON menu_item_location_overrides (tenant_id, location_id);

-- A reusable group of choices, such as "Size" or "Extra toppings", with how many a customer picks:
-- at least min_choices and at most max_choices (NULL means no upper limit).
CREATE TABLE menu_modifier_groups (
    id          uuid        NOT NULL,
    tenant_id   uuid        NOT NULL,
    location_id uuid,
    name        text        NOT NULL,
    min_choices integer     NOT NULL DEFAULT 0,
    max_choices integer,
    archived_at timestamptz,
    created_at  timestamptz NOT NULL DEFAULT now(),
    updated_at  timestamptz NOT NULL DEFAULT now(),
    version     bigint      NOT NULL DEFAULT 0,
    CONSTRAINT pk_menu_modifier_groups PRIMARY KEY (id),
    CONSTRAINT fk_menu_modifier_groups_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE RESTRICT,
    CONSTRAINT fk_menu_modifier_groups_tenant_id_location_id FOREIGN KEY (tenant_id, location_id)
        REFERENCES locations (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT uq_menu_modifier_groups_tenant_id_id UNIQUE (tenant_id, id),
    CONSTRAINT ck_menu_modifier_groups_name CHECK (length(btrim(name)) BETWEEN 1 AND 100),
    CONSTRAINT ck_menu_modifier_groups_min_choices CHECK (min_choices BETWEEN 0 AND 50),
    CONSTRAINT ck_menu_modifier_groups_max_choices
        CHECK (max_choices BETWEEN 1 AND 50 AND max_choices >= min_choices),
    CONSTRAINT ck_menu_modifier_groups_version CHECK (version >= 0)
);

CREATE TRIGGER trg_menu_modifier_groups_set_updated_at
    BEFORE UPDATE ON menu_modifier_groups
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE INDEX ix_menu_modifier_groups_tenant_id_location_id
    ON menu_modifier_groups (tenant_id, location_id);

CREATE TABLE menu_modifier_choices (
    id          uuid           NOT NULL,
    tenant_id   uuid           NOT NULL,
    group_id    uuid           NOT NULL,
    name        text           NOT NULL,
    price_delta numeric(12, 2) NOT NULL DEFAULT 0,
    available   boolean        NOT NULL DEFAULT true,
    sort_order  integer,
    archived_at timestamptz,
    created_at  timestamptz    NOT NULL DEFAULT now(),
    updated_at  timestamptz    NOT NULL DEFAULT now(),
    CONSTRAINT pk_menu_modifier_choices PRIMARY KEY (id),
    CONSTRAINT fk_menu_modifier_choices_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE RESTRICT,
    CONSTRAINT fk_menu_modifier_choices_tenant_id_group_id FOREIGN KEY (tenant_id, group_id)
        REFERENCES menu_modifier_groups (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT uq_menu_modifier_choices_tenant_id_id UNIQUE (tenant_id, id),
    CONSTRAINT uq_menu_modifier_choices_tenant_id_group_id_sort_order
        UNIQUE (tenant_id, group_id, sort_order) DEFERRABLE INITIALLY DEFERRED,
    CONSTRAINT ck_menu_modifier_choices_name CHECK (length(btrim(name)) BETWEEN 1 AND 100),
    CONSTRAINT ck_menu_modifier_choices_price_delta CHECK (price_delta >= 0),
    CONSTRAINT ck_menu_modifier_choices_sort_order CHECK (
        sort_order >= 0 AND (archived_at IS NULL) = (sort_order IS NOT NULL)
    )
);

CREATE TRIGGER trg_menu_modifier_choices_set_updated_at
    BEFORE UPDATE ON menu_modifier_choices
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

-- Which modifier groups an item offers, in display order.
CREATE TABLE menu_item_modifier_groups (
    id         uuid        NOT NULL,
    tenant_id  uuid        NOT NULL,
    item_id    uuid        NOT NULL,
    group_id   uuid        NOT NULL,
    sort_order integer     NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT pk_menu_item_modifier_groups PRIMARY KEY (id),
    CONSTRAINT fk_menu_item_modifier_groups_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE RESTRICT,
    CONSTRAINT fk_menu_item_modifier_groups_tenant_id_item_id FOREIGN KEY (tenant_id, item_id)
        REFERENCES menu_items (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT fk_menu_item_modifier_groups_tenant_id_group_id FOREIGN KEY (tenant_id, group_id)
        REFERENCES menu_modifier_groups (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT uq_menu_item_modifier_groups_tenant_id_item_id_group_id
        UNIQUE (tenant_id, item_id, group_id),
    CONSTRAINT uq_menu_item_modifier_groups_tenant_id_item_id_sort_order
        UNIQUE (tenant_id, item_id, sort_order) DEFERRABLE INITIALLY DEFERRED,
    CONSTRAINT ck_menu_item_modifier_groups_sort_order CHECK (sort_order >= 0)
);

CREATE TRIGGER trg_menu_item_modifier_groups_set_updated_at
    BEFORE UPDATE ON menu_item_modifier_groups
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE INDEX ix_menu_item_modifier_groups_tenant_id_group_id
    ON menu_item_modifier_groups (tenant_id, group_id);
