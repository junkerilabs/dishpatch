-- Least privilege for the runtime login (KAN-288). V24 granted SELECT, INSERT, UPDATE and
-- DELETE on every table, including ones the application never deletes from: financial records,
-- order history, operator accounts and print history. A compromised application login could
-- erase them. This revokes DELETE there, and makes the platform audit log append-only at the
-- privilege level as well as by trigger, matching audit_events in V24.
--
-- What stays: the application legitimately writes operator tables (sign-in, enrolment,
-- recovery) and scheduled_tasks (db-scheduler runs as the application), so those keep their
-- grants; only the deletes no code path performs are removed. Foreign-key cascades (for
-- example deleting a location removes its print jobs) run with the table owner's rights, so
-- they are unaffected.
--
-- A new table is still granted DELETE by V24's ALTER DEFAULT PRIVILEGES. A new financial or
-- history table that the application never deletes from belongs in this list: add a migration
-- that revokes it (CONTRIBUTING.md, "Migrations").
--
-- ${runtime_role} is the login the application's data source uses, as in V24.
DO
$$
DECLARE
    runtime_role constant text := '${runtime_role}';
    protected_table text;
BEGIN
    IF runtime_role = current_user THEN
        RAISE EXCEPTION 'The application and the migrations both connect as %. Give the application its own login (DATABASE_USERNAME) and run migrations as the schema owner (DATABASE_MIGRATION_USERNAME).', current_user;
    END IF;

    EXECUTE format('REVOKE UPDATE, DELETE ON platform_audit_events FROM %I', runtime_role);

    FOREACH protected_table IN ARRAY ARRAY[
        'tenants',
        'platform_operators',
        'orders',
        'order_items',
        'order_status_history',
        'payments',
        'refunds',
        'refund_items',
        'loyalty_ledger_entries',
        'print_jobs'
    ]
    LOOP
        EXECUTE format('REVOKE DELETE ON %I FROM %I', protected_table, runtime_role);
    END LOOP;
END
$$;
