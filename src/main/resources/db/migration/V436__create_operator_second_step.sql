-- Platform operators' second sign-in step (KAN-199): an authenticator app code (TOTP, RFC 6238),
-- with one-time recovery codes for a lost device. Global tables, like the operators themselves.

-- One authenticator per operator. The shared secret is encrypted by the application (Tink, KAN-143)
-- and never stored in the clear. A row without confirmed_at is an enrolment the operator started
-- but has not yet proved with a code.
CREATE TABLE operator_totp_enrolments (
    id                uuid        NOT NULL,
    operator_id       uuid        NOT NULL,
    secret_ciphertext text        NOT NULL,
    confirmed_at      timestamptz,
    -- The newest 30-second step whose code was accepted. A code is accepted only for a later step,
    -- so a code seen once cannot be used again.
    last_used_step    bigint,
    created_at        timestamptz NOT NULL DEFAULT now(),
    updated_at        timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT pk_operator_totp_enrolments PRIMARY KEY (id),
    CONSTRAINT fk_operator_totp_enrolments_operator_id FOREIGN KEY (operator_id)
        REFERENCES platform_operators (id) ON DELETE CASCADE,
    CONSTRAINT uq_operator_totp_enrolments_operator_id UNIQUE (operator_id),
    CONSTRAINT ck_operator_totp_enrolments_secret_ciphertext CHECK (
        length(secret_ciphertext) BETWEEN 1 AND 1000
    ),
    CONSTRAINT ck_operator_totp_enrolments_last_used_step CHECK (last_used_step >= 0)
);

CREATE TRIGGER trg_operator_totp_enrolments_set_updated_at
    BEFORE UPDATE ON operator_totp_enrolments
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

-- Recovery codes, hashed with the password encoder. Each works once.
CREATE TABLE operator_recovery_codes (
    id          uuid        NOT NULL,
    operator_id uuid        NOT NULL,
    code_hash   text        NOT NULL,
    used_at     timestamptz,
    created_at  timestamptz NOT NULL DEFAULT now(),
    updated_at  timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT pk_operator_recovery_codes PRIMARY KEY (id),
    CONSTRAINT fk_operator_recovery_codes_operator_id FOREIGN KEY (operator_id)
        REFERENCES platform_operators (id) ON DELETE CASCADE,
    CONSTRAINT ck_operator_recovery_codes_code_hash CHECK (length(code_hash) BETWEEN 1 AND 500)
);

CREATE TRIGGER trg_operator_recovery_codes_set_updated_at
    BEFORE UPDATE ON operator_recovery_codes
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE INDEX ix_operator_recovery_codes_operator_id ON operator_recovery_codes (operator_id);

-- Sessions started before this change passed only the password step. Refreshing one would now
-- give a token that claims both steps, so every operator signs in again, this time with the code.
DELETE FROM operator_refresh_tokens;
