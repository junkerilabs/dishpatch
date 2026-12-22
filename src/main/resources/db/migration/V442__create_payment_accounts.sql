-- Each location's Stripe connected account (KAN-214, ADR 0019). Dishpatch keeps only the account
-- id and the status Stripe reports; no secret is stored. Status columns are a copy of what Stripe
-- last said, refreshed on every read and by account.updated events (KAN-219).
CREATE TABLE payment_accounts (
    id                uuid        NOT NULL,
    tenant_id         uuid        NOT NULL,
    location_id       uuid        NOT NULL,
    provider          text        NOT NULL,
    -- The provider's id for the connected account, such as acct_123.
    external_id       text        NOT NULL,
    charges_enabled   boolean     NOT NULL DEFAULT false,
    payouts_enabled   boolean     NOT NULL DEFAULT false,
    details_submitted boolean     NOT NULL DEFAULT false,
    -- What Stripe still needs before the account can take or pay out money, as Stripe names it.
    requirements_due  jsonb       NOT NULL DEFAULT '[]',
    -- When Stripe's status was last copied here, so an older report never replaces a newer one.
    status_as_of      timestamptz,
    disconnected_at   timestamptz,
    created_at        timestamptz NOT NULL DEFAULT now(),
    updated_at        timestamptz NOT NULL DEFAULT now(),
    version           bigint      NOT NULL DEFAULT 0,
    CONSTRAINT pk_payment_accounts PRIMARY KEY (id),
    CONSTRAINT uq_payment_accounts_tenant_id_location_id UNIQUE (tenant_id, location_id),
    CONSTRAINT uq_payment_accounts_provider_external_id UNIQUE (provider, external_id),
    CONSTRAINT fk_payment_accounts_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE RESTRICT,
    CONSTRAINT fk_payment_accounts_tenant_id_location_id FOREIGN KEY (tenant_id, location_id)
        REFERENCES locations (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT ck_payment_accounts_provider CHECK (provider IN ('STRIPE')),
    CONSTRAINT ck_payment_accounts_external_id CHECK (length(external_id) BETWEEN 1 AND 255),
    CONSTRAINT ck_payment_accounts_version CHECK (version >= 0)
);

CREATE TRIGGER trg_payment_accounts_set_updated_at
    BEFORE UPDATE ON payment_accounts
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();
