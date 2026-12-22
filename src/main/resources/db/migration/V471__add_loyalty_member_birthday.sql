-- A member's birthday for birthday campaigns (KAN-132): month and day only, which is all a
-- birthday bonus needs. The member sets it; birthday_set_at lets the nightly job skip a birthday
-- set in the last day, so changing it to today does not pay a bonus at once. A bonus is paid at
-- most once per campaign per calendar year, whatever the birthday is changed to.

ALTER TABLE loyalty_members
    ADD COLUMN birth_month     smallint,
    ADD COLUMN birth_day       smallint,
    ADD COLUMN birthday_set_at timestamptz,
    ADD CONSTRAINT ck_loyalty_members_birthday CHECK (
        (birth_month IS NULL AND birth_day IS NULL AND birthday_set_at IS NULL)
        OR (birth_month BETWEEN 1 AND 12
            AND birth_day BETWEEN 1 AND CASE
                WHEN birth_month = 2 THEN 29
                WHEN birth_month IN (4, 6, 9, 11) THEN 30
                ELSE 31
            END
            AND birthday_set_at IS NOT NULL)
    );

-- The nightly job reads the members whose birthday is today.
CREATE INDEX ix_loyalty_members_tenant_id_birth_month_birth_day
    ON loyalty_members (tenant_id, birth_month, birth_day)
    WHERE birth_month IS NOT NULL;
