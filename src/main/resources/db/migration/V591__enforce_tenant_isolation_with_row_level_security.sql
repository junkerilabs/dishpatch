-- A second guard on tenant isolation, in the database (KAN-181). Hibernate's @TenantId and
-- TenantJdbc already limit every statement to one tenant; with these policies a statement that
-- forgets to still reads and writes only that tenant's rows.
--
-- The application names the tenant it acts for in the session setting dishpatch.tenant_id each time
-- it takes a connection. With the setting empty or missing the policies let every row through. That
-- is deliberate: nightly jobs and operator pages span tenants, and the previous release, which a
-- failed deploy goes back to, does not know the setting. So the policies guard against a missing
-- tenant condition, not against someone who can run any SQL as the application's login.
--
-- The schema owner is not held by them, so migrations, backups and foreign keys work as before.
-- Row-level security has no portable SQL; it lives only here and in TenantDataSource.

-- This locks every tenant-owned table for a moment. Behind a long query or a running backup it gives
-- up, and with it the deploy, rather than making the application wait.
SET LOCAL lock_timeout = '5s';

CREATE FUNCTION current_tenant_or_none() RETURNS uuid
    LANGUAGE sql STABLE PARALLEL SAFE
    RETURN CAST(NULLIF(current_setting('dishpatch.tenant_id', true), '') AS uuid);

-- Turns the guard on for one table. A migration that creates a tenant-owned table calls it, and
-- SchemaConventionsIT fails for one that does not. Two things here are for speed, measured on
-- 500,000 orders (docs/security/row-level-security.md): the setting stands in a subquery, so it is
-- read once per statement and not per row, and CASE rather than OR keeps the planner from counting
-- the tenant condition twice, which made it read a location's every order to show the newest 50.
CREATE PROCEDURE isolate_tenant_rows(owned regclass)
    LANGUAGE plpgsql AS
$$
BEGIN
    EXECUTE format('ALTER TABLE %s ENABLE ROW LEVEL SECURITY', owned);
    EXECUTE format('CREATE POLICY tenant_isolation ON %s USING ('
                   'CASE WHEN (SELECT current_tenant_or_none()) IS NULL THEN true '
                   'ELSE tenant_id = (SELECT current_tenant_or_none()) END)', owned);
END
$$;

-- A location belongs to one tenant, which the planner can't know: it took the two conditions of the
-- order lists for independent and expected far too few rows. This tells it, so the lists keep
-- reading their index with the policies on. It comes before the policies because reading a sample of
-- the orders takes a moment, and from the first policy on the tables are locked.
CREATE STATISTICS st_orders_tenant_id_location_id (dependencies, mcv)
    ON tenant_id, location_id FROM orders;
ANALYZE orders;

-- Every table whose rows all belong to a tenant. A table where tenant_id is optional is the
-- platform's own, such as the processing rates, and stays open.
DO
$$
DECLARE
    owned regclass;
    published regclass;
BEGIN
    FOR owned IN
        SELECT c.oid::regclass
          FROM pg_class c
          JOIN pg_attribute a ON a.attrelid = c.oid AND a.attname = 'tenant_id'
         WHERE c.relnamespace = 'public'::regnamespace
           AND c.relkind IN ('r', 'p')
           AND a.attnotnull AND NOT a.attisdropped
         ORDER BY c.relname
    LOOP
        CALL isolate_tenant_rows(owned);
    END LOOP;

    -- A view reads its tables as the view's owner unless told otherwise, which would go round them.
    FOR published IN
        SELECT c.oid::regclass
          FROM pg_class c
         WHERE c.relnamespace = 'public'::regnamespace AND c.relkind = 'v'
           AND NOT EXISTS (SELECT 1 FROM pg_depend d
                            WHERE d.classid = 'pg_class'::regclass AND d.objid = c.oid
                              AND d.deptype = 'e')
    LOOP
        EXECUTE format('ALTER VIEW %s SET (security_invoker = true)', published);
    END LOOP;
END
$$;

REVOKE EXECUTE ON PROCEDURE isolate_tenant_rows(regclass) FROM PUBLIC;
