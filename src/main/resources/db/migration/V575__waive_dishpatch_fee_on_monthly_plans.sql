-- A monthly plan can turn the Dishpatch fee off for the locations on it (KAN-233). It is fixed when
-- the plan is made, so changing a plan never changes the fees of restaurants already on it.
ALTER TABLE plans ADD COLUMN waives_dishpatch_fee boolean DEFAULT false NOT NULL;

-- True from the change that turned a location's fee off until its end was handled, so the fee payer
-- goes back and the owners are told once.
ALTER TABLE location_subscriptions ADD COLUMN fee_waiver_running boolean DEFAULT false NOT NULL;
