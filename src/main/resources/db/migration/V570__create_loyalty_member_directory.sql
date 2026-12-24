-- The loyalty module's published read model for other modules (ADR 0002, KAN-318): which accounts
-- are in the rewards program now, and nothing about their points. Other modules read this view and
-- never loyalty_members; points and tiers come from LoyaltyMembers, which applies the program's
-- rules.
CREATE VIEW loyalty_member_directory AS
SELECT user_id,
       tenant_id
  FROM loyalty_members
 WHERE left_at IS NULL;

-- Read-only for the application: V24's default privileges grant writes on every new relation.
DO
$$
BEGIN
    EXECUTE format('REVOKE INSERT, UPDATE, DELETE ON loyalty_member_directory FROM %I',
                   '${runtime_role}');
END
$$;
