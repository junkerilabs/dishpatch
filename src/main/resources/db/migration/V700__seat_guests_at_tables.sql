-- Table service at a till: the tables of a location's rooms, which guests sit where, and dishes that
-- go to the kitchen course by course (KAN-485, KAN-486). A location without a row here has neither
-- and works as before.
CREATE TABLE dining_setups (
    id          uuid        NOT NULL,
    tenant_id   uuid        NOT NULL,
    location_id uuid        NOT NULL,
    tables_on   boolean     NOT NULL,
    changed_at  timestamptz NOT NULL,
    version     bigint      NOT NULL DEFAULT 0,
    created_at  timestamptz NOT NULL DEFAULT now(),
    updated_at  timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT pk_dining_setups PRIMARY KEY (id),
    CONSTRAINT uq_dining_setups_tenant_id_location_id UNIQUE (tenant_id, location_id),
    CONSTRAINT fk_dining_setups_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE CASCADE,
    CONSTRAINT fk_dining_setups_tenant_id_location_id FOREIGN KEY (tenant_id, location_id)
        REFERENCES locations (tenant_id, id) ON DELETE CASCADE
);

CREATE TRIGGER trg_dining_setups_set_updated_at
    BEFORE UPDATE ON dining_setups
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CALL isolate_tenant_rows('dining_setups');

-- A room is only a name on its tables. A removed table keeps its row, because orders name it.
CREATE TABLE dining_tables (
    id          uuid        NOT NULL,
    tenant_id   uuid        NOT NULL,
    location_id uuid        NOT NULL,
    room        text        NOT NULL,
    name        text        NOT NULL,
    seats       integer     NOT NULL,
    shape       text        NOT NULL,
    -- Where it stands on a plan of its room, in hundredths of the plan's width and height. Without
    -- a place it shows in its room's order.
    plan_left      integer,
    plan_top      integer,
    sort_order  integer     NOT NULL,
    archived_at timestamptz,
    created_at  timestamptz NOT NULL DEFAULT now(),
    updated_at  timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT pk_dining_tables PRIMARY KEY (id),
    CONSTRAINT uq_dining_tables_tenant_id_id UNIQUE (tenant_id, id),
    CONSTRAINT fk_dining_tables_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE CASCADE,
    CONSTRAINT fk_dining_tables_tenant_id_location_id FOREIGN KEY (tenant_id, location_id)
        REFERENCES locations (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT ck_dining_tables_room CHECK (length(btrim(room)) BETWEEN 1 AND 40),
    CONSTRAINT ck_dining_tables_name CHECK (length(btrim(name)) BETWEEN 1 AND 30),
    CONSTRAINT ck_dining_tables_seats CHECK (seats BETWEEN 1 AND 99),
    CONSTRAINT ck_dining_tables_shape CHECK (shape IN ('SQUARE', 'RECTANGLE', 'ROUND')),
    CONSTRAINT ck_dining_tables_plan CHECK (
        (plan_left IS NULL) = (plan_top IS NULL)
        AND plan_left BETWEEN 0 AND 100 AND plan_top BETWEEN 0 AND 100),
    CONSTRAINT ck_dining_tables_sort_order CHECK (sort_order >= 0)
);

CREATE TRIGGER trg_dining_tables_set_updated_at
    BEFORE UPDATE ON dining_tables
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE INDEX ix_dining_tables_tenant_id_location_id ON dining_tables (tenant_id, location_id);

CALL isolate_tenant_rows('dining_tables');

-- Starters, mains, desserts: the order in which dishes go to the kitchen. A removed course keeps its
-- row too.
CREATE TABLE dining_courses (
    id          uuid        NOT NULL,
    tenant_id   uuid        NOT NULL,
    location_id uuid        NOT NULL,
    name        text        NOT NULL,
    sort_order  integer     NOT NULL,
    archived_at timestamptz,
    created_at  timestamptz NOT NULL DEFAULT now(),
    updated_at  timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT pk_dining_courses PRIMARY KEY (id),
    CONSTRAINT uq_dining_courses_tenant_id_id UNIQUE (tenant_id, id),
    CONSTRAINT fk_dining_courses_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE CASCADE,
    CONSTRAINT fk_dining_courses_tenant_id_location_id FOREIGN KEY (tenant_id, location_id)
        REFERENCES locations (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT ck_dining_courses_name CHECK (length(btrim(name)) BETWEEN 1 AND 30),
    CONSTRAINT ck_dining_courses_sort_order CHECK (sort_order >= 0)
);

CREATE TRIGGER trg_dining_courses_set_updated_at
    BEFORE UPDATE ON dining_courses
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE INDEX ix_dining_courses_tenant_id_location_id ON dining_courses (tenant_id, location_id);

CALL isolate_tenant_rows('dining_courses');

-- The course that a category's dishes belong to until staff say otherwise. Dishes of any other
-- category, such as drinks, go to the kitchen at once.
CREATE TABLE course_categories (
    id          uuid        NOT NULL,
    tenant_id   uuid        NOT NULL,
    location_id uuid        NOT NULL,
    course_id   uuid        NOT NULL,
    category_id uuid        NOT NULL,
    created_at  timestamptz NOT NULL DEFAULT now(),
    updated_at  timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT pk_course_categories PRIMARY KEY (id),
    CONSTRAINT uq_course_categories_tenant_id_location_id_category_id
        UNIQUE (tenant_id, location_id, category_id),
    CONSTRAINT fk_course_categories_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE CASCADE,
    CONSTRAINT fk_course_categories_tenant_id_location_id FOREIGN KEY (tenant_id, location_id)
        REFERENCES locations (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT fk_course_categories_tenant_id_course_id FOREIGN KEY (tenant_id, course_id)
        REFERENCES dining_courses (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT fk_course_categories_tenant_id_category_id FOREIGN KEY (tenant_id, category_id)
        REFERENCES menu_categories (tenant_id, id) ON DELETE CASCADE
);

CREATE TRIGGER trg_course_categories_set_updated_at
    BEFORE UPDATE ON course_categories
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

-- The foreign keys.
CREATE INDEX ix_course_categories_tenant_id_course_id ON course_categories (tenant_id, course_id);
CREATE INDEX ix_course_categories_tenant_id_category_id
    ON course_categories (tenant_id, category_id);

CALL isolate_tenant_rows('course_categories');

-- Where an order's guests sit, with the table's name then, and how many they are.
ALTER TABLE orders
    ADD COLUMN table_id uuid,
    ADD COLUMN table_name text,
    ADD COLUMN guests integer,
    ADD CONSTRAINT fk_orders_tenant_id_table_id FOREIGN KEY (tenant_id, table_id)
        REFERENCES dining_tables (tenant_id, id) ON DELETE RESTRICT NOT VALID,
    ADD CONSTRAINT ck_orders_table CHECK ((table_id IS NULL) = (table_name IS NULL)) NOT VALID,
    ADD CONSTRAINT ck_orders_guests CHECK (guests BETWEEN 1 AND 999) NOT VALID;

-- Who at the table gets a dish, and the course it is served with. A held dish is on the order and
-- its bill, and the kitchen does not make it until staff send its course.
ALTER TABLE order_items
    ADD COLUMN seat integer,
    ADD COLUMN course_id uuid,
    ADD COLUMN course_name text,
    ADD COLUMN course_number integer,
    ADD COLUMN held boolean NOT NULL DEFAULT false,
    ADD COLUMN sent_at timestamptz,
    ADD CONSTRAINT fk_order_items_tenant_id_course_id FOREIGN KEY (tenant_id, course_id)
        REFERENCES dining_courses (tenant_id, id) ON DELETE RESTRICT NOT VALID,
    ADD CONSTRAINT ck_order_items_seat CHECK (seat BETWEEN 1 AND 99) NOT VALID,
    ADD CONSTRAINT ck_order_items_course CHECK (
        (course_id IS NULL) = (course_name IS NULL)
        AND (course_id IS NULL) = (course_number IS NULL)) NOT VALID,
    ADD CONSTRAINT ck_order_items_held CHECK (
        NOT held OR (course_id IS NOT NULL AND sent_at IS NULL)) NOT VALID;

-- Built in this transaction, like those of V608: lines still number in the thousands.
CREATE INDEX ix_orders_tenant_id_table_id ON orders (tenant_id, table_id);
CREATE INDEX ix_order_items_tenant_id_course_id ON order_items (tenant_id, course_id);
