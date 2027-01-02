-- Whether the kitchen's expo screen makes an order ready as it finishes it. Without this the order
-- leaves the kitchen's screens, and staff mark it ready at the till or in the admin. Every kitchen
-- goes on as it did.
ALTER TABLE kitchen_setups
    ADD COLUMN expo_marks_ready boolean NOT NULL DEFAULT true;
