-- Fee-payer option 3 becomes "customer pays service fee + credit card surcharge" (KAN-238,
-- product owner Dec 21). The operator records the date the processor and card-network notice was
-- completed and the restaurant's cost of acceptance; the owner acknowledges what the restaurant
-- still covers. Standard SQL only.
ALTER TABLE locations DROP CONSTRAINT ck_locations_fee_payer;

UPDATE locations
SET fee_payer = 'CUSTOMER_SERVICE_FEE_AND_SURCHARGE'
WHERE fee_payer = 'CUSTOMER_ALL';

ALTER TABLE locations
    ADD CONSTRAINT ck_locations_fee_payer
        CHECK (fee_payer IN (
            'RESTAURANT', 'CUSTOMER_PLATFORM_FEE', 'CUSTOMER_SERVICE_FEE_AND_SURCHARGE'
        ));

ALTER TABLE locations ADD COLUMN surcharge_notice_completed_on date;
ALTER TABLE locations ADD COLUMN cost_of_acceptance_rate numeric(6, 5);
ALTER TABLE locations ADD COLUMN surcharge_acknowledged_at timestamptz;
ALTER TABLE locations ADD COLUMN surcharge_acknowledged_by uuid;

ALTER TABLE locations
    ADD CONSTRAINT ck_locations_cost_of_acceptance_rate
        CHECK (cost_of_acceptance_rate >= 0 AND cost_of_acceptance_rate < 1);
