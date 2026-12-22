-- Loyalty on orders (KAN-123, KAN-124, BR-015, ADR 0018): what each order spent and promised, the
-- points members owe after a take-back their balance could not cover, and the ledger row that pays
-- such points back from later earnings.

-- Points a member owes: what a take-back (BR-015) could not take because the member had already
-- spent the points. The balance never goes below zero; later earnings pay these back first.
-- bonus_points_owed is the part that came from a signup bonus: paying it back leaves the qualifying
-- points alone, as the bonus never counted toward a tier.
ALTER TABLE loyalty_members
    ADD COLUMN points_owed integer NOT NULL DEFAULT 0,
    ADD COLUMN bonus_points_owed integer NOT NULL DEFAULT 0,
    ADD CONSTRAINT ck_loyalty_members_points_owed CHECK (points_owed >= 0),
    ADD CONSTRAINT ck_loyalty_members_bonus_points_owed
        CHECK (bonus_points_owed >= 0 AND bonus_points_owed <= points_owed);

-- SIGNUP_BONUS_REVERSAL: a signup bonus taken back with its order. OWED_RECOVERY: points owed paid
-- back from an order's earnings. Both are always negative.
ALTER TABLE loyalty_ledger_entries
    DROP CONSTRAINT ck_loyalty_ledger_entries_entry_type,
    DROP CONSTRAINT ck_loyalty_ledger_entries_points,
    ADD CONSTRAINT ck_loyalty_ledger_entries_entry_type CHECK (entry_type IN (
        'EARN', 'CAMPAIGN_BONUS', 'SIGNUP_BONUS', 'BIRTHDAY_BONUS', 'REDEEM', 'REDEEM_REVERSAL',
        'EARN_REVERSAL', 'SIGNUP_BONUS_REVERSAL', 'ADJUSTMENT', 'EXPIRY', 'OWED_RECOVERY'
    )),
    ADD CONSTRAINT ck_loyalty_ledger_entries_points CHECK (
        CASE
            WHEN entry_type IN (
                'REDEEM', 'EARN_REVERSAL', 'SIGNUP_BONUS_REVERSAL', 'EXPIRY', 'OWED_RECOVERY'
            ) THEN points < 0
            WHEN entry_type = 'ADJUSTMENT' THEN points <> 0
            ELSE points > 0
        END
    );

-- A row is reversed at most once, whichever cancel or refund reverses it. The plain index on the
-- column stays for the foreign key.
CREATE UNIQUE INDEX uq_loyalty_ledger_entries_tenant_id_reverses_entry_id
    ON loyalty_ledger_entries (tenant_id, reverses_entry_id)
    WHERE reverses_entry_id IS NOT NULL;

-- One row per member order placed while the program runs at its location: what the member spent,
-- what the order takes off, and the points it promised, kept here so orders need no loyalty
-- columns. earn_breakdown is the rules engine's breakdown as worked out at placement; later changes
-- to the program never change it. status: PLACED until the order earns (EARNED); REVERSED once a
-- cancel, abandonment or refund took back what it earned, or means it never will.
CREATE TABLE loyalty_orders (
    id               uuid           NOT NULL,
    tenant_id        uuid           NOT NULL,
    order_id         uuid           NOT NULL,
    member_id        uuid           NOT NULL,
    location_id      uuid           NOT NULL,
    earn_breakdown   jsonb          NOT NULL,
    points_promised  integer        NOT NULL,
    first_order      boolean        NOT NULL,
    points_redeemed  integer        NOT NULL DEFAULT 0,
    reward_id        uuid,
    loyalty_discount numeric(12, 2) NOT NULL DEFAULT 0,
    currency         text           NOT NULL,
    status           text           NOT NULL DEFAULT 'PLACED',
    -- What the take-back could not take, added to the member's points owed.
    points_owed      integer        NOT NULL DEFAULT 0,
    created_at       timestamptz    NOT NULL DEFAULT now(),
    updated_at       timestamptz    NOT NULL DEFAULT now(),
    version          bigint         NOT NULL DEFAULT 0,
    CONSTRAINT pk_loyalty_orders PRIMARY KEY (id),
    CONSTRAINT fk_loyalty_orders_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE RESTRICT,
    CONSTRAINT fk_loyalty_orders_tenant_id_order_id FOREIGN KEY (tenant_id, order_id)
        REFERENCES orders (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_loyalty_orders_tenant_id_member_id FOREIGN KEY (tenant_id, member_id)
        REFERENCES loyalty_members (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_loyalty_orders_tenant_id_location_id FOREIGN KEY (tenant_id, location_id)
        REFERENCES locations (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_loyalty_orders_tenant_id_reward_id FOREIGN KEY (tenant_id, reward_id)
        REFERENCES loyalty_rewards (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT uq_loyalty_orders_tenant_id_order_id UNIQUE (tenant_id, order_id),
    CONSTRAINT ck_loyalty_orders_earn_breakdown CHECK (jsonb_typeof(earn_breakdown) = 'object'),
    CONSTRAINT ck_loyalty_orders_points_promised CHECK (points_promised >= 0),
    CONSTRAINT ck_loyalty_orders_points_redeemed CHECK (points_redeemed >= 0),
    -- A reward is bought with points.
    CONSTRAINT ck_loyalty_orders_reward_id CHECK (reward_id IS NULL OR points_redeemed > 0),
    CONSTRAINT ck_loyalty_orders_loyalty_discount CHECK (loyalty_discount >= 0),
    CONSTRAINT ck_loyalty_orders_currency CHECK (currency ~ '^[A-Z]{3}$'),
    CONSTRAINT ck_loyalty_orders_status CHECK (status IN ('PLACED', 'EARNED', 'REVERSED')),
    CONSTRAINT ck_loyalty_orders_points_owed CHECK (points_owed >= 0),
    CONSTRAINT ck_loyalty_orders_version CHECK (version >= 0)
);

CREATE TRIGGER trg_loyalty_orders_set_updated_at
    BEFORE UPDATE ON loyalty_orders
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

-- Also answers whether a member has an order that is not reversed (their first order).
CREATE INDEX ix_loyalty_orders_tenant_id_member_id ON loyalty_orders (tenant_id, member_id);
CREATE INDEX ix_loyalty_orders_tenant_id_location_id ON loyalty_orders (tenant_id, location_id);
CREATE INDEX ix_loyalty_orders_tenant_id_reward_id ON loyalty_orders (tenant_id, reward_id);
