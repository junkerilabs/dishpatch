-- The Stripe customer that holds a signed-in customer's saved cards at one connected account
-- (KAN-113). Payments are direct charges, so each restaurant's Stripe account has its own customers
-- and a card saved at one is not offered at another. Only ids are kept: the cards stay at Stripe.
CREATE TABLE payment_customers (
    id          uuid        NOT NULL,
    tenant_id   uuid        NOT NULL,
    user_id     uuid        NOT NULL,
    -- Stripe's id for the connected account, such as acct_123.
    account_id  text        NOT NULL,
    -- Stripe's id for the customer on that account, such as cus_123.
    external_id text        NOT NULL,
    created_at  timestamptz NOT NULL DEFAULT now(),
    updated_at  timestamptz NOT NULL DEFAULT now(),
    version     bigint      NOT NULL DEFAULT 0,
    CONSTRAINT pk_payment_customers PRIMARY KEY (id),
    CONSTRAINT uq_payment_customers_tenant_id_user_id_account_id
        UNIQUE (tenant_id, user_id, account_id),
    CONSTRAINT uq_payment_customers_account_id_external_id UNIQUE (account_id, external_id),
    CONSTRAINT fk_payment_customers_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE RESTRICT,
    CONSTRAINT fk_payment_customers_tenant_id_user_id FOREIGN KEY (tenant_id, user_id)
        REFERENCES users (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT ck_payment_customers_account_id CHECK (length(account_id) BETWEEN 1 AND 255),
    CONSTRAINT ck_payment_customers_external_id CHECK (length(external_id) BETWEEN 1 AND 255),
    CONSTRAINT ck_payment_customers_version CHECK (version >= 0)
);

CREATE TRIGGER trg_payment_customers_set_updated_at
    BEFORE UPDATE ON payment_customers
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();
