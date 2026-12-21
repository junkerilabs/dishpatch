-- Dishpatch's own fee tiers and the card processing rates the service fee is worked out
-- from (KAN-216, Stripe Connect plan). Both are platform settings that operators keep, so they
-- belong to no tenant, except a processing rate agreed for one location. Rows take effect at a
-- time; a row already in effect is never changed, and a newer row replaces it. Money is
-- numeric(12,2) in the row's currency, like every other amount; rates are fractions like tax_rate.
-- Only standard SQL, so the schema is not tied to one database.

-- A tier gives the Dishpatch fee for orders whose food subtotal after discounts is at least
-- food_subtotal_from. The tiers for a currency in effect at a time are the rows with the latest
-- effective_from at or before it.
CREATE TABLE platform_fee_tiers (
    id                 uuid           NOT NULL,
    currency           text           NOT NULL,
    effective_from     timestamptz    NOT NULL,
    food_subtotal_from numeric(12, 2) NOT NULL,
    dishpatch_fee      numeric(12, 2) NOT NULL,
    created_by         uuid,
    created_at         timestamptz    NOT NULL DEFAULT now(),
    updated_at         timestamptz    NOT NULL DEFAULT now(),
    version            bigint         NOT NULL DEFAULT 0,
    CONSTRAINT pk_platform_fee_tiers PRIMARY KEY (id),
    CONSTRAINT uq_platform_fee_tiers_currency_effective_from_food_subtotal_from
        UNIQUE (currency, effective_from, food_subtotal_from),
    CONSTRAINT ck_platform_fee_tiers_currency
        CHECK (char_length(currency) = 3 AND currency = upper(currency)),
    CONSTRAINT ck_platform_fee_tiers_food_subtotal_from CHECK (food_subtotal_from >= 0),
    CONSTRAINT ck_platform_fee_tiers_dishpatch_fee CHECK (dishpatch_fee >= 0)
);

CREATE TRIGGER trg_platform_fee_tiers_set_updated_at
    BEFORE UPDATE ON platform_fee_tiers
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

-- A processing rate is the percentage and fixed fee the card processor charges. The most specific
-- row in effect wins: a location's rate for a payment method, then the location's rate, then the
-- platform's rate for the method, then the platform default. A location's row names its tenant.
CREATE TABLE processing_rates (
    id             uuid           NOT NULL,
    tenant_id      uuid,
    location_id    uuid,
    payment_method text,
    currency       text           NOT NULL,
    effective_from timestamptz    NOT NULL,
    rate           numeric(6, 5)  NOT NULL,
    fixed_fee      numeric(12, 2) NOT NULL,
    created_by     uuid,
    created_at     timestamptz    NOT NULL DEFAULT now(),
    updated_at     timestamptz    NOT NULL DEFAULT now(),
    version        bigint         NOT NULL DEFAULT 0,
    CONSTRAINT pk_processing_rates PRIMARY KEY (id),
    CONSTRAINT fk_processing_rates_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE RESTRICT,
    CONSTRAINT fk_processing_rates_tenant_id_location_id FOREIGN KEY (tenant_id, location_id)
        REFERENCES locations (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT ck_processing_rates_location CHECK ((tenant_id IS NULL) = (location_id IS NULL)),
    CONSTRAINT ck_processing_rates_payment_method
        CHECK (payment_method IS NULL OR char_length(payment_method) BETWEEN 1 AND 40),
    CONSTRAINT ck_processing_rates_currency
        CHECK (char_length(currency) = 3 AND currency = upper(currency)),
    CONSTRAINT ck_processing_rates_rate CHECK (rate >= 0 AND rate < 1),
    CONSTRAINT ck_processing_rates_fixed_fee CHECK (fixed_fee >= 0)
);

CREATE INDEX ix_processing_rates_tenant_id_location_id ON processing_rates (tenant_id, location_id);
CREATE INDEX ix_processing_rates_currency_effective_from ON processing_rates (currency, effective_from);

CREATE TRIGGER trg_processing_rates_set_updated_at
    BEFORE UPDATE ON processing_rates
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

-- The Dishpatch fee is a flat $1.00 for every order size for now (product owner, Dec 21): one tier
-- from $0.00. Operators add tiers with later start dates when that changes. Stripe's published US
-- card price, 2.9% plus 30 cents, is the platform default rate.
INSERT INTO platform_fee_tiers (id, currency, effective_from, food_subtotal_from, dishpatch_fee)
VALUES ('0194a000-0000-7000-8000-000000000001', 'USD', TIMESTAMP WITH TIME ZONE '2026-01-01 00:00:00+00', 0.00, 1.00);

INSERT INTO processing_rates (id, currency, effective_from, rate, fixed_fee)
VALUES ('0194a000-0000-7000-8000-000000000002', 'USD', TIMESTAMP WITH TIME ZONE '2026-01-01 00:00:00+00', 0.02900, 0.30);
