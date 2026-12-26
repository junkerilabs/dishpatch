-- Orders are kept in one partition per month (KAN-185), so vacuuming, index upkeep and, once
-- orders are archived, dropping a month stay cheap however many orders there are.
--
-- The partition key is the order's own id. Ids are UUIDv7, which start with their creation time, so
-- a range of ids is a range of time. Partitioning by placed_at would force placed_at into the
-- primary key and into every table that references an order; with the id, the keys, the foreign
-- keys and the application stay as they are, and the previous release still runs on this schema.
--
-- Partitioning has no portable SQL, so this and V575 are PostgreSQL only. pg_partman, which the
-- card names first, is not in the image staging and the tests run (postgis/postgis:18-3.7), so
-- create_order_partitions() below does the one thing needed; the application calls it every night.
--
-- No row is rewritten: the existing table becomes the first partition. The foreign keys that point
-- at orders are put back unchecked here and checked in V575, so orders is locked only briefly.

-- The smallest id a moment can have: its milliseconds, then zeros.
CREATE FUNCTION uuid_v7_floor(moment timestamptz) RETURNS uuid
    LANGUAGE sql STABLE STRICT
    RETURN CAST(rpad(lpad(to_hex(CAST(floor(extract(epoch FROM moment) * 1000) AS bigint)),
                          12, '0'), 32, '0') AS uuid);

DO
$$
DECLARE
    runtime_role constant text := '${runtime_role}';
    first_month constant timestamptz :=
        (date_trunc('month', now() AT TIME ZONE 'UTC') + interval '1 month') AT TIME ZONE 'UTC';
    boundary constant uuid := uuid_v7_floor(first_month);
    incoming record;
    item record;
BEGIN
    -- Nothing writes an order while the table is swapped.
    LOCK TABLE orders IN ACCESS EXCLUSIVE MODE;

    -- Every foreign key that points at orders, whichever migration made it.
    CREATE TEMPORARY TABLE incoming_keys ON COMMIT DROP AS
        SELECT conrelid::regclass AS owner, conname AS name, pg_get_constraintdef(oid) AS definition
          FROM pg_constraint
         WHERE contype = 'f' AND confrelid = 'orders'::regclass;
    -- What orders itself needs again, as written: its keys, foreign keys and other indexes.
    CREATE TEMPORARY TABLE own_keys ON COMMIT DROP AS
        SELECT conname AS name, pg_get_constraintdef(oid) AS definition, contype AS kind
          FROM pg_constraint
         WHERE conrelid = 'orders'::regclass AND contype IN ('p', 'u', 'f')
           -- A unique key on a partitioned table must contain the partition key; see below.
           AND conname <> 'uq_orders_tenant_id_location_id_order_number';
    CREATE TEMPORARY TABLE own_indexes ON COMMIT DROP AS
        SELECT i.relname AS name, pg_get_indexdef(i.oid) AS definition
          FROM pg_index x
          JOIN pg_class i ON i.oid = x.indexrelid
         WHERE x.indrelid = 'orders'::regclass
           AND NOT EXISTS (SELECT 1 FROM pg_constraint k WHERE k.conindid = i.oid
                              AND k.conrelid = x.indrelid);

    FOR incoming IN SELECT * FROM incoming_keys LOOP
        EXECUTE format('ALTER TABLE %s DROP CONSTRAINT %I', incoming.owner, incoming.name);
    END LOOP;

    -- The view reads the table it was made on, whatever that is called later.
    DROP VIEW order_counted_orders;

    ALTER TABLE orders RENAME TO orders_initial;
    FOR item IN
        SELECT i.relname AS name FROM pg_index x JOIN pg_class i ON i.oid = x.indexrelid
         WHERE x.indrelid = 'orders_initial'::regclass
    LOOP
        EXECUTE format('ALTER INDEX %I RENAME TO %I', item.name,
                       regexp_replace(item.name, 'orders', 'orders_initial'));
    END LOOP;

    CREATE TABLE orders (LIKE orders_initial INCLUDING DEFAULTS INCLUDING CONSTRAINTS)
        PARTITION BY RANGE (id);
    FOR item IN SELECT * FROM own_keys ORDER BY kind DESC LOOP
        EXECUTE format('ALTER TABLE orders ADD CONSTRAINT %I %s', item.name, item.definition);
    END LOOP;
    FOR item IN SELECT * FROM own_indexes LOOP
        EXECUTE item.definition;
    END LOOP;
    CREATE INDEX ix_orders_tenant_id_location_id_order_number
        ON orders (tenant_id, location_id, order_number);
    CREATE TRIGGER trg_orders_set_updated_at
        BEFORE UPDATE ON orders
        FOR EACH ROW EXECUTE FUNCTION set_updated_at();
    EXECUTE format('REVOKE DELETE ON orders FROM %I', runtime_role);

    -- Takes an id outside every month, so an order can always be placed.
    CREATE TABLE orders_default PARTITION OF orders DEFAULT;
    EXECUTE format('REVOKE DELETE ON orders_default FROM %I', runtime_role);

    -- The application makes only UUIDv7 ids, but a row put in by hand may have any id.
    INSERT INTO orders_default SELECT * FROM orders_initial WHERE id >= boundary;
    DELETE FROM orders_initial WHERE id >= boundary;
    DROP TRIGGER trg_orders_set_updated_at ON orders_initial;
    EXECUTE format('ALTER TABLE orders ATTACH PARTITION orders_initial FOR VALUES FROM (MINVALUE) TO (%L)',
                   boundary);

    FOR incoming IN SELECT * FROM incoming_keys LOOP
        EXECUTE format('ALTER TABLE %s ADD CONSTRAINT %I %s NOT VALID',
                       incoming.owner, incoming.name, incoming.definition);
    END LOOP;
END
$$;

-- As V571 made it.
CREATE VIEW order_counted_orders AS
SELECT tenant_id, location_id, placed_at
  FROM orders
 WHERE status <> 'CANCELLED'
   AND NOT (payment_method = 'ONLINE' AND payment_status IN ('PENDING', 'FAILED'));

-- Makes sure this month and the next ones have their partition; one that exists is left alone. The
-- application's login may not create tables, so this runs with the schema owner's rights, and it
-- can do nothing but add empty partitions. A month is missing only if the nightly task failed for a
-- year; its orders then wait in orders_default, where everything still works.
CREATE FUNCTION create_order_partitions(months_ahead integer) RETURNS integer
    LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, public, pg_temp
AS
$$
DECLARE
    month timestamptz := date_trunc('month', now() AT TIME ZONE 'UTC') AT TIME ZONE 'UTC';
    following timestamptz;
    partition text;
    created integer := 0;
BEGIN
    IF months_ahead NOT BETWEEN 1 AND 36 THEN
        RAISE EXCEPTION 'months_ahead must be from 1 to 36, not %', months_ahead;
    END IF;
    FOR ahead IN 1..months_ahead LOOP
        month := (month AT TIME ZONE 'UTC' + interval '1 month') AT TIME ZONE 'UTC';
        following := (month AT TIME ZONE 'UTC' + interval '1 month') AT TIME ZONE 'UTC';
        partition := 'orders_' || to_char(month AT TIME ZONE 'UTC', 'YYYY_MM');
        CONTINUE WHEN to_regclass('public.' || partition) IS NOT NULL;
        EXECUTE format('CREATE TABLE public.%I PARTITION OF public.orders FOR VALUES FROM (%L) TO (%L)',
                       partition, uuid_v7_floor(month), uuid_v7_floor(following));
        -- V24's default privileges grant deletes on every new table; orders are never deleted.
        EXECUTE format('REVOKE DELETE ON public.%I FROM %I', partition, '${runtime_role}');
        created := created + 1;
    END LOOP;
    RETURN created;
END
$$;

SELECT create_order_partitions(12);

DO
$$
BEGIN
    EXECUTE format('REVOKE INSERT, UPDATE, DELETE ON order_counted_orders FROM %I',
                   '${runtime_role}');
    REVOKE EXECUTE ON FUNCTION create_order_partitions(integer) FROM PUBLIC;
    EXECUTE format('GRANT EXECUTE ON FUNCTION create_order_partitions(integer) TO %I',
                   '${runtime_role}');
END
$$;
