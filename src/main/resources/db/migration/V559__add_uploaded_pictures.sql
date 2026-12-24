-- Uploaded pictures for menu items, announcements and the logo (KAN-317), as locations have had since
-- V405. The public id is kept to delete a picture once it is replaced; a picture at a web address
-- has none, because it is not ours to delete.
ALTER TABLE menu_items
    ADD COLUMN image_public_id text,
    ADD CONSTRAINT ck_menu_items_image_public_id
        CHECK (image_public_id IS NULL OR (length(image_public_id) BETWEEN 1 AND 500 AND image_url IS NOT NULL));

ALTER TABLE location_announcements
    ADD COLUMN image_public_id text,
    ADD CONSTRAINT ck_location_announcements_image_public_id
        CHECK (image_public_id IS NULL OR (length(image_public_id) BETWEEN 1 AND 500 AND image_url IS NOT NULL));

ALTER TABLE tenants
    ADD COLUMN logo_public_id text,
    ADD CONSTRAINT ck_tenants_logo_public_id
        CHECK (logo_public_id IS NULL OR (length(logo_public_id) BETWEEN 1 AND 500 AND logo_url IS NOT NULL));
