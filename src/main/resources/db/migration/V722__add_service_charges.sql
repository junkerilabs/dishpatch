-- A service charge for guests at a table, such as a tip for a large group (KAN-492). The owner sets
-- it beside the tables.
ALTER TABLE dining_setups
    ADD COLUMN service_charge_percent numeric(5, 2),
    ADD COLUMN service_charge_guests integer,
    ADD COLUMN service_charge_taxed boolean NOT NULL DEFAULT false,
    ADD CONSTRAINT ck_dining_setups_service_charge_percent
        CHECK (service_charge_percent > 0 AND service_charge_percent <= 100),
    ADD CONSTRAINT ck_dining_setups_service_charge_guests
        CHECK (service_charge_guests BETWEEN 1 AND 999),
    ADD CONSTRAINT ck_dining_setups_service_charge
        CHECK (service_charge_percent IS NOT NULL
            OR (service_charge_guests IS NULL AND NOT service_charge_taxed));

-- An order keeps the percent it was charged, so a later setting changes no open check.
ALTER TABLE orders
    ADD COLUMN service_charge numeric(10, 2) NOT NULL DEFAULT 0,
    ADD COLUMN service_charge_percent numeric(5, 2),
    ADD COLUMN service_charge_taxed boolean NOT NULL DEFAULT false,
    ADD COLUMN service_charge_origin varchar(20),
    ADD CONSTRAINT ck_orders_service_charge_origin
        CHECK (service_charge_origin IN ('GUESTS', 'STAFF', 'REMOVED')) NOT VALID,
    ADD CONSTRAINT ck_orders_service_charge
        CHECK (service_charge >= 0
            AND (service_charge_percent IS NOT NULL)
                = (service_charge_origin IS NOT NULL AND service_charge_origin <> 'REMOVED')
            AND (service_charge_percent IS NOT NULL
                OR (service_charge = 0 AND NOT service_charge_taxed))) NOT VALID;

-- Every stored order passes the new rule as it passed the old one: its charge is 0.
ALTER TABLE orders DROP CONSTRAINT ck_orders_total;
ALTER TABLE orders ADD CONSTRAINT ck_orders_total
    CHECK (total = subtotal - discount + tax + restaurant_fee + service_charge + delivery_fee + tip
        + online_ordering_fee + credit_card_surcharge) NOT VALID;

-- Taking off a charge that came by itself is a manager's decision.
ALTER TABLE staff_approvals DROP CONSTRAINT ck_staff_approvals_action;
ALTER TABLE staff_approvals ADD CONSTRAINT ck_staff_approvals_action CHECK (
    action IN ('CANCEL_ORDER', 'DISCOUNT', 'CASH_DRAWER', 'CLOSE_DRAWER', 'REOPEN_DRAWER',
               'SERVICE_CHARGE')) NOT VALID;
