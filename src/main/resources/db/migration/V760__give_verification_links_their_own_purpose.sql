-- A link that confirms an email address gets a purpose of its own, so the reset endpoint can refuse
-- it. Until now these links were stored as RESET.
ALTER TABLE password_reset_tokens
    DROP CONSTRAINT ck_password_reset_tokens_purpose,
    ADD CONSTRAINT ck_password_reset_tokens_purpose
        CHECK (purpose IN ('RESET', 'INVITATION', 'VERIFICATION'));

-- Links already sent keep doing what they were sent for. A reset link works for 30 minutes and a
-- verification link for 48 hours, so an unused RESET token that lives an hour or more and belongs to
-- someone who has not confirmed their address is a verification link.
UPDATE password_reset_tokens t
SET purpose = 'VERIFICATION'
FROM users u
WHERE u.tenant_id = t.tenant_id
  AND u.id = t.user_id
  AND u.email_verified_at IS NULL
  AND t.purpose = 'RESET'
  AND t.used_at IS NULL
  AND t.expires_at - t.created_at >= interval '1 hour';
