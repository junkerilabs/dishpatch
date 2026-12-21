-- The identity module's published read model for other modules (ADR 0002): who a user is, and
-- nothing about how they sign in. Other modules read this view and never the users table, which
-- ArchitectureRulesTest checks. It leaves out the password hash, lockout counters, verification and
-- version columns on purpose; add a column here only when another module needs it.
--
-- active is false for a disabled account. Users are never deleted while other records point at
-- them (foreign keys restrict), so a member's user is always here; a future anonymization changes
-- name and email in users, and this view shows the change.
CREATE VIEW identity_user_directory AS
SELECT id AS user_id,
       tenant_id,
       name,
       email,
       CASE WHEN status = 'ACTIVE' THEN TRUE ELSE FALSE END AS active
  FROM users;

-- Read-only for the application: V24's default privileges grant writes on every new relation.
DO
$$
BEGIN
    EXECUTE format('REVOKE INSERT, UPDATE, DELETE ON identity_user_directory FROM %I',
                   '${runtime_role}');
END
$$;
