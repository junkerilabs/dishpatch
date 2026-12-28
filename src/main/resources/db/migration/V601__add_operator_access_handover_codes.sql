-- The console hands an operator's work inside a restaurant to the restaurant's admin with a code
-- that works once, for a minute (KAN-354). Only its hash is kept, with when the operator last
-- entered an authenticator code, which the admin's token repeats. A new code replaces the last one.
ALTER TABLE operator_access_sessions ADD COLUMN handover_code_hash text;
ALTER TABLE operator_access_sessions ADD COLUMN handover_expires_at timestamptz;
ALTER TABLE operator_access_sessions ADD COLUMN handover_authenticated_at timestamptz;

ALTER TABLE operator_access_sessions ADD CONSTRAINT ck_operator_access_sessions_handover CHECK (
    (handover_code_hash IS NULL) = (handover_expires_at IS NULL)
    AND (handover_code_hash IS NULL) = (handover_authenticated_at IS NULL)
);
ALTER TABLE operator_access_sessions
    ADD CONSTRAINT uq_operator_access_sessions_tenant_id_handover_code_hash
    UNIQUE (tenant_id, handover_code_hash);
