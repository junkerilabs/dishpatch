-- KAN-321: an administrator adds an operator, who chooses their own password through a one-time
-- emailed link, so nobody else ever knows it. invited_at is set until they do. Only the newest
-- link works: the row holds one token, as its SHA-256 hash.
ALTER TABLE platform_operators
    ADD COLUMN invited_at timestamptz,
    ADD COLUMN invitation_token_hash text,
    ADD COLUMN invitation_expires_at timestamptz,
    ADD CONSTRAINT uq_platform_operators_invitation_token_hash UNIQUE (invitation_token_hash),
    ADD CONSTRAINT ck_platform_operators_invitation_token_hash
        CHECK (length(invitation_token_hash) = 64),
    ADD CONSTRAINT ck_platform_operators_invitation
        CHECK (
            (invitation_token_hash IS NULL AND invitation_expires_at IS NULL)
            OR (invitation_token_hash IS NOT NULL AND invitation_expires_at IS NOT NULL
                AND invited_at IS NOT NULL)
        );
