-- A location's own Dishpatch fee tiers (KAN-237): rows with a tenant and location override the
-- platform default for that location as a whole table. A location row with no fee marks the date
-- from which the location goes back to the platform default.
ALTER TABLE platform_fee_tiers ADD COLUMN tenant_id uuid;
ALTER TABLE platform_fee_tiers ADD COLUMN location_id uuid;
ALTER TABLE platform_fee_tiers ALTER COLUMN dishpatch_fee DROP NOT NULL;

ALTER TABLE platform_fee_tiers
    ADD CONSTRAINT fk_platform_fee_tiers_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE RESTRICT;
ALTER TABLE platform_fee_tiers
    ADD CONSTRAINT fk_platform_fee_tiers_tenant_id_location_id FOREIGN KEY (tenant_id, location_id)
        REFERENCES locations (tenant_id, id) ON DELETE CASCADE;
ALTER TABLE platform_fee_tiers
    ADD CONSTRAINT ck_platform_fee_tiers_location CHECK ((tenant_id IS NULL) = (location_id IS NULL));
ALTER TABLE platform_fee_tiers
    ADD CONSTRAINT ck_platform_fee_tiers_platform_fee
        CHECK (dishpatch_fee IS NOT NULL OR location_id IS NOT NULL);

-- One row per threshold and start, for the platform and for each location.
ALTER TABLE platform_fee_tiers
    DROP CONSTRAINT uq_platform_fee_tiers_currency_effective_from_food_subtotal_from;
ALTER TABLE platform_fee_tiers
    ADD CONSTRAINT uq_platform_fee_tiers_location_schedule
        UNIQUE (tenant_id, location_id, currency, effective_from, food_subtotal_from);
-- Unique constraints treat null locations as distinct, so platform rows need a partial index.
CREATE UNIQUE INDEX uq_platform_fee_tiers_platform_schedule
    ON platform_fee_tiers (currency, effective_from, food_subtotal_from)
    WHERE location_id IS NULL;
CREATE INDEX ix_platform_fee_tiers_tenant_id_location_id
    ON platform_fee_tiers (tenant_id, location_id);
