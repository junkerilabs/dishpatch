-- A location's own fee is the "Restaurant fee" (KAN-227), so it never shares a name with the
-- Dishpatch "Service fee" the customer may pay on top. Renaming a column keeps its data and the
-- checks that use it; only the check named after the old column is renamed too.
ALTER TABLE locations RENAME COLUMN service_fee TO restaurant_fee;
ALTER TABLE locations RENAME CONSTRAINT ck_locations_service_fee TO ck_locations_restaurant_fee;
ALTER TABLE orders RENAME COLUMN service_fee TO restaurant_fee;
