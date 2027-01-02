-- The restaurant's own app in the stores (KAN-431). Its website says with these which app belongs
-- to it, so that a phone opens the restaurant's links in the app. All of them are public.
-- The id is the same in both stores, belongs to one restaurant and never changes once it is set.
ALTER TABLE tenants
    ADD COLUMN app_store_id             text,
    ADD COLUMN app_apple_team_id        text,
    ADD COLUMN app_android_certificates text[] NOT NULL DEFAULT '{}',
    ADD COLUMN app_store_url            text,
    ADD COLUMN play_store_url           text,
    ADD CONSTRAINT uq_tenants_app_store_id UNIQUE (app_store_id),
    ADD CONSTRAINT ck_tenants_app_store_id
        CHECK (app_store_id ~ '^[a-z][a-z0-9]*(\.[a-z][a-z0-9]*)+$'
               AND char_length(app_store_id) <= 155),
    ADD CONSTRAINT ck_tenants_app_apple_team_id
        CHECK (app_apple_team_id ~ '^[A-Z0-9]{10}$'),
    ADD CONSTRAINT ck_tenants_app_android_certificates
        CHECK (cardinality(app_android_certificates) <= 5),
    ADD CONSTRAINT ck_tenants_app_store_url
        CHECK (app_store_url LIKE 'https://apps.apple.com/%' AND char_length(app_store_url) <= 2048),
    ADD CONSTRAINT ck_tenants_play_store_url
        CHECK (play_store_url LIKE 'https://play.google.com/%'
               AND char_length(play_store_url) <= 2048),
    ADD CONSTRAINT ck_tenants_app_has_an_id
        CHECK (app_store_id IS NOT NULL
               OR (app_apple_team_id IS NULL AND cardinality(app_android_certificates) = 0
                   AND app_store_url IS NULL AND play_store_url IS NULL));
