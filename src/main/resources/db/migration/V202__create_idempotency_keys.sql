-- Idempotency keys for order and payment requests (KAN-96). A key is scoped to its caller, so one
-- caller can never replay another's response. The key row is written in the same transaction as the
-- work, so other requests only ever see finished keys; the response is kept until the key expires.
CREATE TABLE idempotency_keys (
    id              uuid        NOT NULL,
    tenant_id       uuid        NOT NULL,
    caller          text        NOT NULL,
    operation       text        NOT NULL,
    idempotency_key text        NOT NULL,
    request_hash    text        NOT NULL,
    status          text        NOT NULL DEFAULT 'IN_PROGRESS',
    response_status integer,
    response_body   jsonb,
    expires_at      timestamptz NOT NULL,
    created_at      timestamptz NOT NULL DEFAULT now(),
    updated_at      timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT pk_idempotency_keys PRIMARY KEY (id),
    CONSTRAINT fk_idempotency_keys_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE CASCADE,
    CONSTRAINT uq_idempotency_keys_tenant_id_caller_operation_idempotency_key
        UNIQUE (tenant_id, caller, operation, idempotency_key),
    CONSTRAINT ck_idempotency_keys_caller CHECK (length(caller) BETWEEN 1 AND 200),
    CONSTRAINT ck_idempotency_keys_operation CHECK (operation IN ('CREATE_ORDER', 'CREATE_PAYMENT')),
    CONSTRAINT ck_idempotency_keys_idempotency_key
        CHECK (length(idempotency_key) BETWEEN 1 AND 255),
    CONSTRAINT ck_idempotency_keys_request_hash CHECK (request_hash ~ '^[0-9a-f]{64}$'),
    CONSTRAINT ck_idempotency_keys_status CHECK (status IN ('IN_PROGRESS', 'COMPLETED')),
    CONSTRAINT ck_idempotency_keys_response CHECK (
        (status = 'COMPLETED') = (response_status IS NOT NULL)
        AND (response_status IS NULL OR response_status BETWEEN 100 AND 599)
    )
);

CREATE TRIGGER trg_idempotency_keys_set_updated_at
    BEFORE UPDATE ON idempotency_keys
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

-- The cleanup job removes expired keys across tenants.
CREATE INDEX ix_idempotency_keys_expires_at ON idempotency_keys (expires_at);
