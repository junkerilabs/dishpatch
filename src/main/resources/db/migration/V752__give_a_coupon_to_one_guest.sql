-- A code for one guest (KAN-515): only an order with this address may use it. Empty for every coupon
-- that owners make themselves.
ALTER TABLE coupons ADD COLUMN guest_email text;

ALTER TABLE coupons ADD CONSTRAINT ck_coupons_guest_email
    CHECK (guest_email = lower(guest_email) AND length(guest_email) BETWEEN 3 AND 320) NOT VALID;

CREATE INDEX ix_coupons_tenant_id_guest_email ON coupons (tenant_id, guest_email);
