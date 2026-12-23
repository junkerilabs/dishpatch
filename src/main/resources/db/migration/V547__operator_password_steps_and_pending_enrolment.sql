-- Operator password-step tokens belong to one sign-in attempt and are spent once (KAN-245), and
-- pending authenticator enrolments expire and limit restarts (KAN-246).

CREATE TABLE operator_password_steps (
    id          uuid        NOT NULL,
    operator_id uuid        NOT NULL,
    expires_at  timestamptz NOT NULL,
    used_at     timestamptz,
    created_at  timestamptz NOT NULL DEFAULT now(),
    updated_at  timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT pk_operator_password_steps PRIMARY KEY (id),
    CONSTRAINT fk_operator_password_steps_operator_id FOREIGN KEY (operator_id)
        REFERENCES platform_operators (id) ON DELETE CASCADE
);

CREATE TRIGGER trg_operator_password_steps_set_updated_at
    BEFORE UPDATE ON operator_password_steps
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE INDEX ix_operator_password_steps_operator_id ON operator_password_steps (operator_id);
CREATE INDEX ix_operator_password_steps_expires_at ON operator_password_steps (expires_at);

ALTER TABLE operator_totp_enrolments
    ADD COLUMN pending_expires_at timestamptz,
    ADD COLUMN start_count integer NOT NULL DEFAULT 0,
    ADD COLUMN starts_window_started_at timestamptz,
    ADD CONSTRAINT ck_operator_totp_enrolments_start_count CHECK (start_count >= 0);

-- A pending secret from before this change has no expiry; the application treats it as expired,
-- so enrolment is restarted instead of confirming a secret of unbounded age.
