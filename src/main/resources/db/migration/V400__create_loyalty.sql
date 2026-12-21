-- Loyalty program tables (KAN-120, ADR 0018). One program per tenant: its settings, tiers,
-- rewards and campaigns, the members, and the points ledger.
--
-- The ledger is the record of every point: each earn, redemption, reversal, expiry and manual
-- adjustment is one row that is never changed or removed (the triggers below refuse it). A
-- member's balance is a cached sum of their rows, raised and lowered by one conditional statement
-- in the same transaction as the row, so it never goes below zero and always matches the ledger;
-- a check compares the two (KAN-132 runs it nightly).
--
-- Tiers, rewards and campaigns are archived rather than deleted, so past ledger rows, orders and
-- members keep pointing at them. Points are whole numbers; amounts are numeric(12,2) in the
-- currency of the order they are used on.

-- The program's settings. The application creates the row with these defaults the first time it
-- is read; the program stays off until an owner enables it.
CREATE TABLE loyalty_settings (
    id                      uuid           NOT NULL,
    tenant_id               uuid           NOT NULL,
    enabled                 boolean        NOT NULL DEFAULT false,
    -- Points for each whole currency unit paid, before any tier multiplier.
    points_per_dollar       numeric(6, 2)  NOT NULL DEFAULT 1,
    -- Pay with points: blocks of redeem_points worth redeem_value each.
    points_discount_enabled boolean        NOT NULL DEFAULT true,
    redeem_points           integer        NOT NULL DEFAULT 100,
    redeem_value            numeric(12, 2) NOT NULL DEFAULT 5.00,
    min_redeem_points       integer        NOT NULL DEFAULT 100,
    -- The largest share of the subtotal after the coupon that points may pay.
    max_redeem_percent      integer        NOT NULL DEFAULT 50,
    -- Paid once, with the member's first order that earns points.
    signup_bonus            integer        NOT NULL DEFAULT 0,
    tiers_enabled           boolean        NOT NULL DEFAULT false,
    -- The months of earning that count toward a tier; 0 counts every month.
    tier_window_months      integer        NOT NULL DEFAULT 12,
    expiry_enabled          boolean        NOT NULL DEFAULT false,
    -- The whole balance expires after this many months without activity.
    expiry_months           integer        NOT NULL DEFAULT 12,
    created_at              timestamptz    NOT NULL DEFAULT now(),
    updated_at              timestamptz    NOT NULL DEFAULT now(),
    version                 bigint         NOT NULL DEFAULT 0,
    CONSTRAINT pk_loyalty_settings PRIMARY KEY (id),
    CONSTRAINT fk_loyalty_settings_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE RESTRICT,
    CONSTRAINT uq_loyalty_settings_tenant_id UNIQUE (tenant_id),
    CONSTRAINT ck_loyalty_settings_points_per_dollar CHECK (points_per_dollar BETWEEN 0 AND 1000),
    CONSTRAINT ck_loyalty_settings_redeem_points CHECK (redeem_points BETWEEN 1 AND 1000000),
    CONSTRAINT ck_loyalty_settings_redeem_value CHECK (redeem_value > 0 AND redeem_value <= 10000),
    -- At least one block, so a redemption that meets the minimum is always possible.
    CONSTRAINT ck_loyalty_settings_min_redeem_points
        CHECK (min_redeem_points >= redeem_points AND min_redeem_points <= 1000000),
    CONSTRAINT ck_loyalty_settings_max_redeem_percent CHECK (max_redeem_percent BETWEEN 1 AND 100),
    CONSTRAINT ck_loyalty_settings_signup_bonus CHECK (signup_bonus BETWEEN 0 AND 1000000),
    CONSTRAINT ck_loyalty_settings_tier_window_months CHECK (tier_window_months BETWEEN 0 AND 120),
    CONSTRAINT ck_loyalty_settings_expiry_months CHECK (expiry_months BETWEEN 1 AND 120),
    CONSTRAINT ck_loyalty_settings_version CHECK (version >= 0)
);

CREATE TRIGGER trg_loyalty_settings_set_updated_at
    BEFORE UPDATE ON loyalty_settings
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

-- A tier members reach by the points they earn within the tier window. Names and thresholds are
-- unique among the tiers that are not archived, without regard to case for names (legacy checked
-- this in code only).
CREATE TABLE loyalty_tiers (
    id              uuid          NOT NULL,
    tenant_id       uuid          NOT NULL,
    name            text          NOT NULL,
    min_points      integer       NOT NULL DEFAULT 0,
    earn_multiplier numeric(4, 2) NOT NULL DEFAULT 1,
    -- Shown to members; no rule reads it.
    benefits        text,
    active          boolean       NOT NULL DEFAULT true,
    archived_at     timestamptz,
    created_at      timestamptz   NOT NULL DEFAULT now(),
    updated_at      timestamptz   NOT NULL DEFAULT now(),
    version         bigint        NOT NULL DEFAULT 0,
    CONSTRAINT pk_loyalty_tiers PRIMARY KEY (id),
    CONSTRAINT fk_loyalty_tiers_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE RESTRICT,
    CONSTRAINT uq_loyalty_tiers_tenant_id_id UNIQUE (tenant_id, id),
    CONSTRAINT ck_loyalty_tiers_name CHECK (length(btrim(name)) BETWEEN 1 AND 50),
    CONSTRAINT ck_loyalty_tiers_min_points CHECK (min_points >= 0),
    CONSTRAINT ck_loyalty_tiers_earn_multiplier CHECK (earn_multiplier BETWEEN 1 AND 10),
    CONSTRAINT ck_loyalty_tiers_benefits CHECK (length(benefits) <= 1000),
    CONSTRAINT ck_loyalty_tiers_version CHECK (version >= 0)
);

CREATE TRIGGER trg_loyalty_tiers_set_updated_at
    BEFORE UPDATE ON loyalty_tiers
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE UNIQUE INDEX uq_loyalty_tiers_tenant_id_lower_name
    ON loyalty_tiers (tenant_id, lower(name)) WHERE archived_at IS NULL;
CREATE UNIQUE INDEX uq_loyalty_tiers_tenant_id_min_points
    ON loyalty_tiers (tenant_id, min_points) WHERE archived_at IS NULL;

-- A reward in the catalog that a member buys with points. The one column that matches the type is
-- set: the free item, the amount off, or the percent off with its optional cap.
CREATE TABLE loyalty_rewards (
    id              uuid           NOT NULL,
    tenant_id       uuid           NOT NULL,
    name            text           NOT NULL,
    description     text,
    image_url       text,
    type            text           NOT NULL,
    points_cost     integer        NOT NULL,
    -- FREE_ITEM: one of this item at its base price; its modifiers are still charged.
    menu_item_id    uuid,
    amount_off      numeric(12, 2),
    percent_off     integer,
    max_discount    numeric(12, 2),
    -- The subtotal after the coupon that an order needs before the reward applies.
    min_subtotal    numeric(12, 2),
    min_tier_id     uuid,
    starts_at       timestamptz,
    ends_at         timestamptz,
    -- Caps count redemptions that were not reversed.
    max_redemptions integer,
    max_per_member  integer,
    active          boolean        NOT NULL DEFAULT true,
    display_order   integer        NOT NULL DEFAULT 0,
    archived_at     timestamptz,
    created_at      timestamptz    NOT NULL DEFAULT now(),
    updated_at      timestamptz    NOT NULL DEFAULT now(),
    version         bigint         NOT NULL DEFAULT 0,
    CONSTRAINT pk_loyalty_rewards PRIMARY KEY (id),
    CONSTRAINT fk_loyalty_rewards_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE RESTRICT,
    CONSTRAINT fk_loyalty_rewards_tenant_id_menu_item_id FOREIGN KEY (tenant_id, menu_item_id)
        REFERENCES menu_items (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_loyalty_rewards_tenant_id_min_tier_id FOREIGN KEY (tenant_id, min_tier_id)
        REFERENCES loyalty_tiers (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT uq_loyalty_rewards_tenant_id_id UNIQUE (tenant_id, id),
    CONSTRAINT ck_loyalty_rewards_name CHECK (length(btrim(name)) BETWEEN 1 AND 100),
    CONSTRAINT ck_loyalty_rewards_description CHECK (length(description) <= 1000),
    CONSTRAINT ck_loyalty_rewards_image_url CHECK (length(image_url) BETWEEN 1 AND 500),
    CONSTRAINT ck_loyalty_rewards_type CHECK (type IN ('FREE_ITEM', 'AMOUNT_OFF', 'PERCENT_OFF')),
    CONSTRAINT ck_loyalty_rewards_terms CHECK (
        CASE type
            WHEN 'FREE_ITEM' THEN menu_item_id IS NOT NULL AND amount_off IS NULL
                AND percent_off IS NULL AND max_discount IS NULL
            WHEN 'AMOUNT_OFF' THEN amount_off IS NOT NULL AND menu_item_id IS NULL
                AND percent_off IS NULL AND max_discount IS NULL
            ELSE percent_off IS NOT NULL AND menu_item_id IS NULL AND amount_off IS NULL
        END
    ),
    CONSTRAINT ck_loyalty_rewards_points_cost CHECK (points_cost >= 1),
    CONSTRAINT ck_loyalty_rewards_amounts
        CHECK (amount_off > 0 AND max_discount > 0 AND min_subtotal >= 0),
    CONSTRAINT ck_loyalty_rewards_percent_off CHECK (percent_off BETWEEN 1 AND 100),
    CONSTRAINT ck_loyalty_rewards_ends_at CHECK (ends_at > starts_at),
    CONSTRAINT ck_loyalty_rewards_limits CHECK (max_redemptions >= 1 AND max_per_member >= 1),
    CONSTRAINT ck_loyalty_rewards_display_order CHECK (display_order >= 0),
    CONSTRAINT ck_loyalty_rewards_version CHECK (version >= 0)
);

CREATE TRIGGER trg_loyalty_rewards_set_updated_at
    BEFORE UPDATE ON loyalty_rewards
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE INDEX ix_loyalty_rewards_tenant_id_menu_item_id ON loyalty_rewards (tenant_id, menu_item_id);
CREATE INDEX ix_loyalty_rewards_tenant_id_min_tier_id ON loyalty_rewards (tenant_id, min_tier_id);

-- The locations a reward is limited to; a reward with no rows is offered at every location.
CREATE TABLE loyalty_reward_locations (
    id          uuid        NOT NULL,
    tenant_id   uuid        NOT NULL,
    reward_id   uuid        NOT NULL,
    location_id uuid        NOT NULL,
    created_at  timestamptz NOT NULL DEFAULT now(),
    updated_at  timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT pk_loyalty_reward_locations PRIMARY KEY (id),
    CONSTRAINT fk_loyalty_reward_locations_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE RESTRICT,
    CONSTRAINT fk_loyalty_reward_locations_tenant_id_reward_id FOREIGN KEY (tenant_id, reward_id)
        REFERENCES loyalty_rewards (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT fk_loyalty_reward_locations_tenant_id_location_id
        FOREIGN KEY (tenant_id, location_id)
        REFERENCES locations (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT uq_loyalty_reward_locations_tenant_id_reward_id_location_id
        UNIQUE (tenant_id, reward_id, location_id)
);

CREATE TRIGGER trg_loyalty_reward_locations_set_updated_at
    BEFORE UPDATE ON loyalty_reward_locations
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE INDEX ix_loyalty_reward_locations_tenant_id_location_id
    ON loyalty_reward_locations (tenant_id, location_id);

-- A campaign that adds points to orders (MULTIPLIER, ITEM_BONUS, FIRST_ORDER) or gives a birthday
-- bonus from the nightly job (BIRTHDAY). Days of the week are ISO numbers, 1 for Monday to 7 for
-- Sunday, compared in the time zone of the order's location; none means every day.
CREATE TABLE loyalty_campaigns (
    id           uuid          NOT NULL,
    tenant_id    uuid          NOT NULL,
    name         text          NOT NULL,
    description  text,
    type         text          NOT NULL,
    multiplier   numeric(4, 2),
    bonus_points integer,
    days_of_week smallint[],
    starts_at    timestamptz,
    ends_at      timestamptz,
    min_tier_id  uuid,
    active       boolean       NOT NULL DEFAULT true,
    archived_at  timestamptz,
    created_by   uuid,
    created_at   timestamptz   NOT NULL DEFAULT now(),
    updated_at   timestamptz   NOT NULL DEFAULT now(),
    version      bigint        NOT NULL DEFAULT 0,
    CONSTRAINT pk_loyalty_campaigns PRIMARY KEY (id),
    CONSTRAINT fk_loyalty_campaigns_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE RESTRICT,
    CONSTRAINT fk_loyalty_campaigns_tenant_id_min_tier_id FOREIGN KEY (tenant_id, min_tier_id)
        REFERENCES loyalty_tiers (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_loyalty_campaigns_tenant_id_created_by FOREIGN KEY (tenant_id, created_by)
        REFERENCES users (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT uq_loyalty_campaigns_tenant_id_id UNIQUE (tenant_id, id),
    CONSTRAINT ck_loyalty_campaigns_name CHECK (length(btrim(name)) BETWEEN 1 AND 100),
    CONSTRAINT ck_loyalty_campaigns_description CHECK (length(description) <= 1000),
    CONSTRAINT ck_loyalty_campaigns_type
        CHECK (type IN ('MULTIPLIER', 'ITEM_BONUS', 'FIRST_ORDER', 'BIRTHDAY')),
    CONSTRAINT ck_loyalty_campaigns_terms CHECK (
        CASE type
            WHEN 'MULTIPLIER' THEN multiplier IS NOT NULL AND bonus_points IS NULL
            WHEN 'BIRTHDAY' THEN bonus_points IS NOT NULL AND multiplier IS NULL
                AND days_of_week IS NULL
            ELSE bonus_points IS NOT NULL AND multiplier IS NULL
        END
    ),
    CONSTRAINT ck_loyalty_campaigns_multiplier CHECK (multiplier > 1 AND multiplier <= 10),
    CONSTRAINT ck_loyalty_campaigns_bonus_points CHECK (bonus_points BETWEEN 1 AND 1000000),
    CONSTRAINT ck_loyalty_campaigns_days_of_week CHECK (
        cardinality(days_of_week) BETWEEN 1 AND 7
        AND days_of_week <@ ARRAY[1, 2, 3, 4, 5, 6, 7]::smallint[]
    ),
    CONSTRAINT ck_loyalty_campaigns_ends_at CHECK (ends_at > starts_at),
    CONSTRAINT ck_loyalty_campaigns_version CHECK (version >= 0)
);

CREATE TRIGGER trg_loyalty_campaigns_set_updated_at
    BEFORE UPDATE ON loyalty_campaigns
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE INDEX ix_loyalty_campaigns_tenant_id_min_tier_id
    ON loyalty_campaigns (tenant_id, min_tier_id);
CREATE INDEX ix_loyalty_campaigns_tenant_id_created_by ON loyalty_campaigns (tenant_id, created_by);

-- One limit on a campaign: the locations it runs at, or the items an ITEM_BONUS pays for. A
-- campaign with no LOCATION rows runs at every location.
CREATE TABLE loyalty_campaign_scopes (
    id           uuid        NOT NULL,
    tenant_id    uuid        NOT NULL,
    campaign_id  uuid        NOT NULL,
    kind         text        NOT NULL,
    location_id  uuid,
    menu_item_id uuid,
    created_at   timestamptz NOT NULL DEFAULT now(),
    updated_at   timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT pk_loyalty_campaign_scopes PRIMARY KEY (id),
    CONSTRAINT fk_loyalty_campaign_scopes_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE RESTRICT,
    CONSTRAINT fk_loyalty_campaign_scopes_tenant_id_campaign_id
        FOREIGN KEY (tenant_id, campaign_id)
        REFERENCES loyalty_campaigns (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT fk_loyalty_campaign_scopes_tenant_id_location_id
        FOREIGN KEY (tenant_id, location_id)
        REFERENCES locations (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT fk_loyalty_campaign_scopes_tenant_id_menu_item_id
        FOREIGN KEY (tenant_id, menu_item_id)
        REFERENCES menu_items (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT uq_loyalty_campaign_scopes_tenant_id_campaign_id_target UNIQUE NULLS NOT DISTINCT
        (tenant_id, campaign_id, location_id, menu_item_id),
    CONSTRAINT ck_loyalty_campaign_scopes_kind CHECK (
        CASE kind
            WHEN 'LOCATION' THEN location_id IS NOT NULL AND menu_item_id IS NULL
            WHEN 'ITEM' THEN menu_item_id IS NOT NULL AND location_id IS NULL
            ELSE false
        END
    )
);

CREATE TRIGGER trg_loyalty_campaign_scopes_set_updated_at
    BEFORE UPDATE ON loyalty_campaign_scopes
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE INDEX ix_loyalty_campaign_scopes_tenant_id_location_id
    ON loyalty_campaign_scopes (tenant_id, location_id);
CREATE INDEX ix_loyalty_campaign_scopes_tenant_id_menu_item_id
    ON loyalty_campaign_scopes (tenant_id, menu_item_id);

-- A signed-in customer in the program, created on their first earn or redemption. balance is the
-- cached sum of their ledger rows and lifetime_points the points earned all time; both are changed
-- only by the ledger's conditional update. left_at is set while the member has opted out: the
-- balance and history are kept, but nothing is earned or redeemed.
CREATE TABLE loyalty_members (
    id                  uuid        NOT NULL,
    tenant_id           uuid        NOT NULL,
    user_id             uuid        NOT NULL,
    balance             integer     NOT NULL DEFAULT 0,
    lifetime_points     integer     NOT NULL DEFAULT 0,
    -- The expiry clock: the last earn, bonus, redemption or adjustment.
    last_activity_at    timestamptz,
    -- The tier the member's qualifying points reach, refreshed after ledger changes.
    tier_id             uuid,
    -- A tier set by staff, in force until tier_override_until (none: until cleared).
    tier_override_id    uuid,
    tier_override_until timestamptz,
    left_at             timestamptz,
    created_at          timestamptz NOT NULL DEFAULT now(),
    updated_at          timestamptz NOT NULL DEFAULT now(),
    version             bigint      NOT NULL DEFAULT 0,
    CONSTRAINT pk_loyalty_members PRIMARY KEY (id),
    CONSTRAINT fk_loyalty_members_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE RESTRICT,
    -- A member's ledger rows are financial records, so the member and their user stay.
    CONSTRAINT fk_loyalty_members_tenant_id_user_id FOREIGN KEY (tenant_id, user_id)
        REFERENCES users (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_loyalty_members_tenant_id_tier_id FOREIGN KEY (tenant_id, tier_id)
        REFERENCES loyalty_tiers (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_loyalty_members_tenant_id_tier_override_id
        FOREIGN KEY (tenant_id, tier_override_id)
        REFERENCES loyalty_tiers (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT uq_loyalty_members_tenant_id_id UNIQUE (tenant_id, id),
    CONSTRAINT uq_loyalty_members_tenant_id_user_id UNIQUE (tenant_id, user_id),
    CONSTRAINT ck_loyalty_members_balance CHECK (balance >= 0),
    CONSTRAINT ck_loyalty_members_lifetime_points CHECK (lifetime_points >= 0),
    CONSTRAINT ck_loyalty_members_tier_override_until
        CHECK (tier_override_until IS NULL OR tier_override_id IS NOT NULL),
    CONSTRAINT ck_loyalty_members_version CHECK (version >= 0)
);

CREATE TRIGGER trg_loyalty_members_set_updated_at
    BEFORE UPDATE ON loyalty_members
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE INDEX ix_loyalty_members_tenant_id_tier_id ON loyalty_members (tenant_id, tier_id);
CREATE INDEX ix_loyalty_members_tenant_id_tier_override_id
    ON loyalty_members (tenant_id, tier_override_id);

-- The points ledger. points is signed: positive for earns, bonuses and restored redemptions,
-- negative for redemptions, reversed earns and expiry, either for adjustments. balance_after is
-- the member's balance once the row applied.
--
-- What caused a row is (source_type, source_id): the order or refund, the adjustment, the job run
-- or the member. source_key tells apart rows of one type from one source, such as each campaign's
-- bonus on an order or each cumulative partial-refund reversal. The unique key on all five stops a
-- retried or concurrent call from awarding the same points twice.
CREATE TABLE loyalty_ledger_entries (
    id                uuid        NOT NULL,
    tenant_id         uuid        NOT NULL,
    member_id         uuid        NOT NULL,
    entry_type        text        NOT NULL,
    points            integer     NOT NULL,
    balance_after     integer     NOT NULL,
    source_type       text        NOT NULL,
    source_id         uuid        NOT NULL,
    source_key        text        NOT NULL DEFAULT '',
    order_id          uuid,
    campaign_id       uuid,
    reward_id         uuid,
    reverses_entry_id uuid,
    -- Shown to the member.
    reason            text,
    -- Shown to staff only.
    internal_note     text,
    created_by        uuid,
    created_at        timestamptz NOT NULL DEFAULT now(),
    updated_at        timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT pk_loyalty_ledger_entries PRIMARY KEY (id),
    -- Ledger rows are financial records: nothing they point at is ever cascaded into them.
    CONSTRAINT fk_loyalty_ledger_entries_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE RESTRICT,
    CONSTRAINT fk_loyalty_ledger_entries_tenant_id_member_id FOREIGN KEY (tenant_id, member_id)
        REFERENCES loyalty_members (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_loyalty_ledger_entries_tenant_id_order_id FOREIGN KEY (tenant_id, order_id)
        REFERENCES orders (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_loyalty_ledger_entries_tenant_id_campaign_id
        FOREIGN KEY (tenant_id, campaign_id)
        REFERENCES loyalty_campaigns (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_loyalty_ledger_entries_tenant_id_reward_id FOREIGN KEY (tenant_id, reward_id)
        REFERENCES loyalty_rewards (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_loyalty_ledger_entries_tenant_id_reverses_entry_id
        FOREIGN KEY (tenant_id, reverses_entry_id)
        REFERENCES loyalty_ledger_entries (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_loyalty_ledger_entries_tenant_id_created_by FOREIGN KEY (tenant_id, created_by)
        REFERENCES users (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT uq_loyalty_ledger_entries_tenant_id_id UNIQUE (tenant_id, id),
    CONSTRAINT uq_loyalty_ledger_entries_source
        UNIQUE (tenant_id, source_type, source_id, entry_type, source_key),
    CONSTRAINT ck_loyalty_ledger_entries_entry_type CHECK (entry_type IN (
        'EARN', 'CAMPAIGN_BONUS', 'SIGNUP_BONUS', 'BIRTHDAY_BONUS', 'REDEEM', 'REDEEM_REVERSAL',
        'EARN_REVERSAL', 'ADJUSTMENT', 'EXPIRY'
    )),
    CONSTRAINT ck_loyalty_ledger_entries_points CHECK (
        CASE
            WHEN entry_type IN ('REDEEM', 'EARN_REVERSAL', 'EXPIRY') THEN points < 0
            WHEN entry_type = 'ADJUSTMENT' THEN points <> 0
            ELSE points > 0
        END
    ),
    CONSTRAINT ck_loyalty_ledger_entries_balance_after CHECK (balance_after >= 0),
    CONSTRAINT ck_loyalty_ledger_entries_source_type
        CHECK (source_type IN ('ORDER', 'REFUND', 'ADJUSTMENT', 'JOB', 'MEMBER')),
    CONSTRAINT ck_loyalty_ledger_entries_source_key CHECK (length(source_key) <= 200),
    CONSTRAINT ck_loyalty_ledger_entries_reason CHECK (length(reason) BETWEEN 1 AND 255),
    CONSTRAINT ck_loyalty_ledger_entries_internal_note CHECK (length(internal_note) <= 1000)
);

-- Kept for the schema conventions; an update is refused by the trigger below before it applies.
CREATE TRIGGER trg_loyalty_ledger_entries_set_updated_at
    BEFORE UPDATE ON loyalty_ledger_entries
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE FUNCTION refuse_loyalty_ledger_change() RETURNS trigger
    LANGUAGE plpgsql AS
$$
BEGIN
    RAISE EXCEPTION 'loyalty_ledger_entries is append-only: % is not allowed', TG_OP
        USING ERRCODE = 'insufficient_privilege';
END;
$$;

-- Fires before set_updated_at (triggers run in name order), for every database user.
CREATE TRIGGER trg_loyalty_ledger_entries_append_only
    BEFORE UPDATE OR DELETE ON loyalty_ledger_entries
    FOR EACH ROW EXECUTE FUNCTION refuse_loyalty_ledger_change();

CREATE TRIGGER trg_loyalty_ledger_entries_no_truncate
    BEFORE TRUNCATE ON loyalty_ledger_entries
    FOR EACH STATEMENT EXECUTE FUNCTION refuse_loyalty_ledger_change();

-- A member's history newest first; also serves the foreign key to members.
CREATE INDEX ix_loyalty_ledger_entries_tenant_id_member_id_created_at
    ON loyalty_ledger_entries (tenant_id, member_id, created_at DESC);
CREATE INDEX ix_loyalty_ledger_entries_tenant_id_order_id
    ON loyalty_ledger_entries (tenant_id, order_id);
CREATE INDEX ix_loyalty_ledger_entries_tenant_id_campaign_id
    ON loyalty_ledger_entries (tenant_id, campaign_id);
CREATE INDEX ix_loyalty_ledger_entries_tenant_id_reward_id
    ON loyalty_ledger_entries (tenant_id, reward_id);
CREATE INDEX ix_loyalty_ledger_entries_tenant_id_reverses_entry_id
    ON loyalty_ledger_entries (tenant_id, reverses_entry_id);
CREATE INDEX ix_loyalty_ledger_entries_tenant_id_created_by
    ON loyalty_ledger_entries (tenant_id, created_by);

-- The audit trail of a member's tier: each change of the tier in force, and each override set or
-- cleared by staff.
CREATE TABLE loyalty_tier_changes (
    id           uuid        NOT NULL,
    tenant_id    uuid        NOT NULL,
    member_id    uuid        NOT NULL,
    from_tier_id uuid,
    to_tier_id   uuid,
    reason       text        NOT NULL,
    note         text,
    created_by   uuid,
    created_at   timestamptz NOT NULL DEFAULT now(),
    updated_at   timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT pk_loyalty_tier_changes PRIMARY KEY (id),
    CONSTRAINT fk_loyalty_tier_changes_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE RESTRICT,
    CONSTRAINT fk_loyalty_tier_changes_tenant_id_member_id FOREIGN KEY (tenant_id, member_id)
        REFERENCES loyalty_members (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_loyalty_tier_changes_tenant_id_from_tier_id
        FOREIGN KEY (tenant_id, from_tier_id)
        REFERENCES loyalty_tiers (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_loyalty_tier_changes_tenant_id_to_tier_id FOREIGN KEY (tenant_id, to_tier_id)
        REFERENCES loyalty_tiers (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_loyalty_tier_changes_tenant_id_created_by FOREIGN KEY (tenant_id, created_by)
        REFERENCES users (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT ck_loyalty_tier_changes_reason CHECK (reason IN (
        'QUALIFIED', 'DOWNGRADED', 'OVERRIDE_SET', 'OVERRIDE_CLEARED', 'TIER_REMOVED'
    )),
    CONSTRAINT ck_loyalty_tier_changes_note CHECK (length(note) <= 255)
);

CREATE TRIGGER trg_loyalty_tier_changes_set_updated_at
    BEFORE UPDATE ON loyalty_tier_changes
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE INDEX ix_loyalty_tier_changes_tenant_id_member_id_created_at
    ON loyalty_tier_changes (tenant_id, member_id, created_at DESC);
CREATE INDEX ix_loyalty_tier_changes_tenant_id_from_tier_id
    ON loyalty_tier_changes (tenant_id, from_tier_id);
CREATE INDEX ix_loyalty_tier_changes_tenant_id_to_tier_id
    ON loyalty_tier_changes (tenant_id, to_tier_id);
CREATE INDEX ix_loyalty_tier_changes_tenant_id_created_by
    ON loyalty_tier_changes (tenant_id, created_by);
