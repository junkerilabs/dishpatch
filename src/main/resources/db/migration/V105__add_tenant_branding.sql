-- Branding and legal links the storefront shows for a tenant (KAN-80). All optional; links are
-- https only so a storefront never loads mixed content.
ALTER TABLE tenants
    ADD COLUMN logo_url    text,
    ADD COLUMN brand_color text,
    ADD COLUMN terms_url   text,
    ADD COLUMN privacy_url text,
    ADD CONSTRAINT ck_tenants_logo_url CHECK (logo_url ~ '^https://' AND length(logo_url) <= 2048),
    ADD CONSTRAINT ck_tenants_brand_color CHECK (brand_color ~ '^#[0-9a-f]{6}$'),
    ADD CONSTRAINT ck_tenants_terms_url CHECK (terms_url ~ '^https://' AND length(terms_url) <= 2048),
    ADD CONSTRAINT ck_tenants_privacy_url
        CHECK (privacy_url ~ '^https://' AND length(privacy_url) <= 2048);
