-- The application connects with its own login, separate from the schema owner that runs these
-- migrations (KAN-209). The runtime login reads and writes rows; it cannot create, alter or drop
-- anything, can only add and read audit events, and cannot touch Flyway's history. The audit
-- triggers from V22 stay as a second guard against the owner.
--
-- ${runtime_role} is the login the application's data source uses (DatabaseConfiguration). It
-- must exist before this runs: deploy/postgres/create-runtime-login.sh creates it.
DO
$$
DECLARE
    runtime_role constant text := '${runtime_role}';
BEGIN
    IF runtime_role = current_user THEN
        RAISE EXCEPTION 'The application and the migrations both connect as %. Give the application its own login (DATABASE_USERNAME) and run migrations as the schema owner (DATABASE_MIGRATION_USERNAME).', current_user;
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = runtime_role) THEN
        RAISE EXCEPTION 'The runtime login % does not exist. Create it with deploy/postgres/create-runtime-login.sh before migrating.', runtime_role;
    END IF;

    EXECUTE format('GRANT CONNECT ON DATABASE %I TO %I', current_database(), runtime_role);
    EXECUTE format('GRANT USAGE ON SCHEMA public TO %I', runtime_role);

    -- Every table and sequence that exists now ...
    EXECUTE format('GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA public TO %I',
                   runtime_role);
    EXECUTE format('GRANT USAGE, SELECT ON ALL SEQUENCES IN SCHEMA public TO %I', runtime_role);
    -- ... and every one that later migrations create, since the same owner creates them.
    EXECUTE format('ALTER DEFAULT PRIVILEGES IN SCHEMA public '
                   'GRANT SELECT, INSERT, UPDATE, DELETE ON TABLES TO %I', runtime_role);
    EXECUTE format('ALTER DEFAULT PRIVILEGES IN SCHEMA public '
                   'GRANT USAGE, SELECT ON SEQUENCES TO %I', runtime_role);

    EXECUTE format('REVOKE UPDATE, DELETE ON audit_events FROM %I', runtime_role);
    EXECUTE format('REVOKE INSERT, UPDATE, DELETE ON %I FROM %I', '${flyway:table}', runtime_role);
END
$$;
