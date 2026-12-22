-- KAN-242: operators get only as much as their job needs. SUPPORT reads, BILLING also changes
-- plans, fees and rates, ADMIN also manages tenants, owner invitations and authenticators. Every
-- operator so far could do everything, so each one keeps that as ADMIN. New operators start with
-- the least.
ALTER TABLE platform_operators DROP CONSTRAINT ck_platform_operators_role;

UPDATE platform_operators SET role = 'ADMIN' WHERE role = 'OPERATOR';

ALTER TABLE platform_operators ALTER COLUMN role SET DEFAULT 'SUPPORT';

ALTER TABLE platform_operators
    ADD CONSTRAINT ck_platform_operators_role CHECK (role IN ('SUPPORT', 'BILLING', 'ADMIN'));
