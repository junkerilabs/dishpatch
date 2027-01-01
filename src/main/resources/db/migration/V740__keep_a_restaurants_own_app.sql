-- The restaurant's own app in the stores (KAN-431). Its website says with these which app belongs
-- to it, so that a phone opens the restaurant's links in the app. All of them are public.
ALTER TABLE tenants
    ADD COLUMN app_ios_id               text,
    ADD COLUMN app_android_package      text,
    ADD COLUMN app_android_certificates text[] NOT NULL DEFAULT '{}',
    ADD COLUMN app_store_url            text,
    ADD COLUMN play_store_url           text,
    ADD CONSTRAINT ck_tenants_app_ios_id
        CHECK (app_ios_id ~ '^[A-Z0-9]{10}\.[A-Za-z0-9.-]{1,155}$'),
    ADD CONSTRAINT ck_tenants_app_android_package
        CHECK (app_android_package ~ '^[A-Za-z][A-Za-z0-9_]*(\.[A-Za-z][A-Za-z0-9_]*)+$'
               AND char_length(app_android_package) <= 255),
    ADD CONSTRAINT ck_tenants_app_android_certificates
        CHECK (cardinality(app_android_certificates) <= 5
               AND (app_android_package IS NOT NULL OR cardinality(app_android_certificates) = 0)),
    ADD CONSTRAINT ck_tenants_app_store_url
        CHECK (app_store_url LIKE 'https://apps.apple.com/%' AND char_length(app_store_url) <= 2048),
    ADD CONSTRAINT ck_tenants_play_store_url
        CHECK (play_store_url LIKE 'https://play.google.com/%'
               AND char_length(play_store_url) <= 2048);
