-- State values are stored as the Java enum constant names (UPPER_SNAKE_CASE), the same spelling the
-- API uses, so JPA maps them with @Enumerated(EnumType.STRING) and no converter. No environment
-- holds real tenants yet, so the values are rewritten in place.

ALTER TABLE tenants DROP CONSTRAINT ck_tenants_status;

UPDATE tenants SET status = upper(status);

ALTER TABLE tenants ALTER COLUMN status SET DEFAULT 'ACTIVE';

ALTER TABLE tenants
    ADD CONSTRAINT ck_tenants_status CHECK (status IN ('ACTIVE', 'SUSPENDED'));
