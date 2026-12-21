-- A location's photo, uploaded straight to Cloudinary and confirmed before it is stored (KAN-82).
-- The public id is kept to delete the photo when it is replaced or removed.
ALTER TABLE locations
    ADD COLUMN image_url       text,
    ADD COLUMN image_public_id text,
    ADD CONSTRAINT ck_locations_image
        CHECK ((image_url IS NULL) = (image_public_id IS NULL)),
    ADD CONSTRAINT ck_locations_image_url
        CHECK (image_url ~ '^https://' AND length(image_url) <= 2048),
    ADD CONSTRAINT ck_locations_image_public_id
        CHECK (length(image_public_id) BETWEEN 1 AND 500);
