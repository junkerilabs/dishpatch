-- Operators add storefront domains and prove control of each with a DNS TXT record before it
-- routes requests (KAN-158). Domains registered before this were added by hand and already serve
-- requests, so they count as verified.
ALTER TABLE tenant_domains
    ADD COLUMN verification_token text,
    ADD COLUMN verified_at        timestamptz;

UPDATE tenant_domains
SET verification_token = replace(gen_random_uuid()::text, '-', ''),
    verified_at        = now();

ALTER TABLE tenant_domains
    ALTER COLUMN verification_token SET NOT NULL,
    ADD CONSTRAINT ck_tenant_domains_verification_token
        CHECK (verification_token ~ '^[0-9a-f]{32}$');
