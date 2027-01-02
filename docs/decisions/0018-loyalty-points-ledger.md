# 18. Loyalty points in an append-only ledger with a cached balance, worked out by one pure rules engine

- **Status:** Accepted
- **Date:** 2026-12-21
- **Story:** KAN-120, KAN-121; administration KAN-126, KAN-129, KAN-130, KAN-131; public program
  and quotes KAN-122; member self-service KAN-125; members, adjustments and ledger lists KAN-127,
  KAN-128; points on orders KAN-123, KAN-124 (BR-015)

## Context

Points are money to a member: they buy rewards and pay part of an order. The legacy backend kept a
cached balance on `users` and a ledger table beside it, but its duplicate check was a free-text key
unique across all tenants, the tier rules lived in code only, and several rules were worked out in
more than one service ([legacy review](../legacy-review.md)). The new module must never lose or
double a point when an order hook is retried or two checkouts run at once, must be able to prove
every balance from its history, and must give the same answer for a checkout quote and the saved
order. Orders and payments call loyalty, never the other way round (ADR 0002).

## Options considered

| Option | For | Against |
| --- | --- | --- |
| Ledger rows plus a cached balance moved by one conditional statement | Balance read is one column; never negative under concurrency; provable from the rows | Two places hold the balance, so a check must compare them |
| Balance summed from the ledger on every read | One source of truth | A sum per read and per redemption; "never negative" needs a lock or a serializable transaction anyway |
| Balance on the member, changed through JPA with optimistic locking | Familiar | Retries on every concurrent change; a stale entity saved later can undo a posting |

## Decision

Every point is a row in `loyalty_ledger_entries`, and the member's balance is a cached sum of their
rows, changed in the same transaction as each row. One pure rules engine works out what an order
earns. The rules:

### Ledger

1. **Rows never change.** Each earn, campaign bonus, signup or birthday bonus, redemption,
   reversal, expiry and manual adjustment is one row. A database trigger refuses `UPDATE`,
   `DELETE` and `TRUNCATE` for every user; a mistake is put right with a new row. Everything a row
   points at, and the member it belongs to, is `ON DELETE RESTRICT` (ADR 0011).
2. **Each type has a sign.** Earns, bonuses and restored redemptions are positive; redemptions,
   reversed earns and signup bonuses, points owed paid back (`OWED_RECOVERY`) and expiry are
   negative; adjustments go either way. Zero is never stored. A
   `CHECK` holds this in the database and `LedgerEntry.Type` in code.
3. **One posting per cause.** A row's cause is `(source_type, source_id)`: the order, the refund,
   the adjustment, the job run or the member. `source_key` tells apart rows of one type from one
   source, such as each campaign's bonus on an order. The unique key `(tenant_id, source_type,
   source_id, entry_type, source_key)` makes a retried or concurrent posting land once; posting
   the same key again returns the first row and leaves the balance alone.
4. **The balance moves with one conditional statement.** `LoyaltyLedger.post` locks the member's
   row, returns the existing row if the key was posted before, then runs `UPDATE loyalty_members
   SET balance = balance + :points ... WHERE ... AND balance + :points >= 0 RETURNING balance` and
   adds the row with that `balance_after`. No row comes back when the balance is too small, and the
   posting fails with `LOYALTY_INSUFFICIENT_POINTS`. The lock makes postings for one member run one
   at a time, so a repeated posting finds the first row; the condition, not the lock, is what keeps
   a balance from going below zero. Callers join their own transaction, so points and the order
   commit or roll back together.
5. **The balance is provable.** The member entity maps the balance, lifetime points and last
   activity read-only, so saving a member loaded earlier can never undo a posting. A check
   (`LoyaltyLedger.balanceMismatches`) lists members whose balance differs from the sum of their
   rows; the nightly job (KAN-132) runs it and reports any.
6. **What else a row moves.** Lifetime points: earns, bonuses and adjustments raise them; reversed
   earns and signup bonuses, points owed paid back and negative adjustments lower them, never below
   zero. Activity, which restarts the expiry clock: earns, bonuses, adjustments and redemptions.
   Qualifying points, which decide the tier: earns, campaign and birthday bonuses, reversed earns
   and points owed paid back, within the tier window. A reversed signup bonus
   (`SIGNUP_BONUS_REVERSAL`) leaves them alone, as the bonus never counted.
7. **Catalog rows are archived, not deleted.** A program has at most 100 rewards and 100 campaigns
   that are not archived, as many as the rules read (`ProgramReads.CATALOG_LIMIT`, KAN-280).
   Tiers, rewards and campaigns have an `archived_at` and a `version`, so the ledger, members and
   orders keep pointing at them. Types and states are `text` with a `CHECK`.
8. **A row is reversed at most once in all.** A reversal row names the row it reverses in
   `reverses_entry_id`. Spent points come back whole, and a partial unique index (V442.1, V777)
   refuses a second row. Earned points may go back in parts, one for each refund;
   `loyalty_orders.refunded_share` says which share is gone, under the order record's lock.

### Rules engine

`EarnRules` is the only place an order's points are worked out. It is pure: the caller passes an
`OrderSnapshot`, the `ProgramTerms`, the member's tier in force and the campaigns, and gets an
`EarnBreakdown` of rows saying which rule gave what. Each rule is a small class, run in order:

1. `BaseEarn`: `floor(paid x pointsPerDollar)`, then `floor(that x tier multiplier)`. The paid
   amount is the subtotal after the coupon less the loyalty discount, never below zero; tax, tip
   and fees never earn.
2. `MultiplierCampaignBonus`: the best multiplier campaign that applies adds
   `floor(points x m) - points`, on top of the tier multiplier.
3. `ItemCampaignBonus`: each item campaign that applies adds its bonus per unit of its items.
4. `FirstOrderCampaignBonus`: the biggest first-order bonus, on the member's first order only.

An order whose paid amount is zero, because a coupon, reward or points covered the food, earns
nothing: no campaign adds a bonus to it, and it does not pay the signup bonus (KAN-280).

A campaign applies when it is active at the order's time, runs on that ISO day of the week in the
location's time zone and at the order's location, and the member meets its minimum tier. Ties go
to the campaign with the smaller id, so the result never depends on load order. Birthday campaigns
never apply to orders. Rewards (`Reward`), pay with points and expiry (`ProgramTerms`) and tiers
(`Tier`) are pure helpers of the same kind.

### Rounding

- **Points are whole and rounded down** at every step (`RoundingMode.FLOOR` on non-negative
  values), so a member never gets a fraction of a point and the breakdown rows add up to the total.
- **Money from points or a reward is rounded down** to the currency's smallest unit
  (`RoundingMode.DOWN`), so points and rewards never take off more than they state. A reward's
  percent is worked out at full precision, capped by its maximum, then rounded; every reward
  discount is capped at the subtotal after the coupon.
- **Pay with points** uses whole blocks: `min(floor(subtotalAfterCoupon x maxPercent / 100 /
  blockValue), floor(balance / blockPoints)) x blockPoints`, and nothing when that is under the
  minimum. The value of `n` points is `n x blockValue / blockPoints`, rounded down.
- **Months** for expiry and the tier window are calendar months counted in UTC.

### Administration

- **Who.** Owners and managers read the settings, numbers and catalog; only owners change them,
  because one program covers every location (legacy: admin writes, admin or manager reads).
- **Settings.** One row per tenant, written the first time an owner saves; until then the defaults
  read at version 0, and a saved row reads at its version plus one, so a client that read the
  defaults cannot overwrite the first save. The program can be limited to some locations
  (`loyalty_settings_locations`, V408); none means every location.
- **Numbers.** Aggregate SQL over the ledger for a period of local days in a time zone the caller
  names, `to` inclusive. Issued: earns, every bonus and positive adjustments. Redeemed: net of
  redemptions given back. Active members: those who earned, were given or spent points in the
  period (not those who only lost points). Outstanding points and their value at the block value
  are as of now.
- **Tier refresh.** Creating, changing or archiving a tier, or turning tiers on or changing the
  tier window, schedules a db-scheduler task that works out every member's tier again in batches
  of 500, each batch in its own transaction with its members locked, so two runs at once never
  record a change twice. One `loyalty_tier_changes` row per change of the tier in force:
  `TIER_REMOVED` when the old tier was archived or switched off, otherwise `QUALIFIED` or
  `DOWNGRADED` by threshold. Tiers are put in a new order by moving their thresholds; each change
  must leave the thresholds unique, so two tiers swap in two steps.
- **Rewards and campaigns.** Deleting one archives it, so the ledger rows and orders that name it
  keep pointing at it; restoring brings it back paused, so staff check it before members see it.
  Only the values a type uses are kept (a free item's item, an amount off, a percent off and its
  cap; a multiplier, or bonus points and, for item bonuses, items), and the others are cleared, as
  legacy did. A list's status is worked out in the query in the same order as `Reward.status`
  (archived, expired, sold out, paused, scheduled, active) and `Campaign.status` (archived, ended,
  paused, scheduled, active), so a status filter pages correctly. A reward's redemptions count only
  those not given back. Name searches match `%`, `_` and `\` literally. Items belong to the menu
  module, which loyalty may not call, so the foreign key to `menu_items` is the check that an item
  exists.
- **Campaign overlap.** Campaigns may overlap freely; nothing refuses two at once. When several
  apply to an order the rules engine decides: only the best multiplier applies, every item bonus
  adds up, and only the biggest first-order bonus applies; birthday campaigns are paid by the
  nightly job, once per campaign per year. Start and end are instants, which the UI works out from
  the restaurant's local dates (tenants have no time zone of their own); days of the week are
  matched in the time zone of the order's location.
- **Members** (`/api/v1/loyalty/members`, KAN-127). Members are named by their user id. Owners
  and managers read the list and a member's page and history; the list is read by keyset on the
  sort asked for (`balance` by default, `lifetimePoints`, `lastActivityAt`, `name` or `joinedAt`,
  each `asc` or `desc`) and the member's id, and its cursor names the sort, so a cursor made for
  one sort is refused for another. Searches match the name or email with `%`, `_` and `\`
  matched literally. The tier the list shows and filters on is the tier in force as of the last
  tier refresh (an override in force, otherwise the stored tier), worked out in the list's SQL;
  a member's page works it out from their points at the time of the read, as self-service does.
  A member's name, email and whether their account is active come from the identity module's
  published view, `identity_user_directory` (ADR 0002), read in plain SQL bound to the tenant
  (`MemberDirectory`, `LedgerReports`, `MemberBalances`), never from the `users` table. A
  disabled account stays in the list with `accountActive` false, since its points are still
  owed; a member's user can't be deleted (the foreign key restricts it), and a renamed or
  anonymized user shows as the view does.
- **Manual adjustments** (`POST /members/{userId}/adjustments`). One `ADJUSTMENT` ledger row
  posted through `LoyaltyLedger.post`, never an edit of the balance, with a required reason the
  member sees (1 to 255 characters), an optional note only staff see and the staff member as
  `created_by`. Owners may move up to 1,000,000 points at once; more is refused with
  `LOYALTY_ADJUSTMENT_OVER_LIMIT` (422). Removing more
  than the balance is refused with `LOYALTY_INSUFFICIENT_POINTS` (422) and says the balance; the
  ledger's conditional update stays the guard against a race. A user who is not a member yet
  becomes one with their first adjustment. Each adjustment is audited
  (`LOYALTY_POINTS_ADJUSTED`). As in legacy, adjustments move lifetime points but not qualifying
  points; unlike legacy they restart the expiry clock.
- **Manager limits and owner approval** (KAN-261, from the Dec 22 code review). Nobody adjusts
  their own points, and an owner can't approve an adjustment of theirs (`LOYALTY_ADJUSTMENT_SELF`,
  422). A manager may move up to 500 points at once and add up to 1,000 points across all members
  in a rolling 24 hours (`AdjustmentLimit`), so splitting a large gift into small ones gains
  nothing. Anything larger is not refused but kept in `loyalty_pending_adjustments` (V473) and
  answered with 202; owners list what waits (`GET /pending-adjustments`, oldest first) and approve
  it, which posts the row with the owner as `created_by`, or decline it, each once
  (`LOYALTY_PENDING_ADJUSTMENT_DECIDED`, 409). The points a manager's requests add count toward
  that manager's day total, by when the request was made, while it waits and once approved (the
  approved row is posted by the owner, so it is counted once, through the request); a declined or
  expired request stops counting. So asking for a large adjustment never leaves room for more small
  ones. A request nobody decided within 7 days expires in the nightly run (`EXPIRED`, audited as
  `LOYALTY_ADJUSTMENT_EXPIRED`), whether or not the program is on. Each member of staff's
  adjustments are checked one at a time under a lock on their row in `loyalty_adjusters` (saved on
  their first adjustment), so two at once can't both fit under the day total or both miss the
  alert.
  Removals don't count toward it, since they mint nothing. A request for an owner, and every tenth adjustment by
  one member of staff in 24 hours (an owner's approvals count as theirs), raise an alert: a `LOYALTY_ADJUSTMENT_ALERT` audit row on the
  staff member, a warning in the log and the `dishpatch.loyalty.adjustment.alerts` meter by kind.
  Requests, approvals and declines are audited too.
- **Tier overrides** (`PUT` and `DELETE /members/{userId}/tier-override`, owners only). The tier
  must be switched on and not archived (`LOYALTY_TIER_UNKNOWN`) and the end, if any, in the
  future (`LOYALTY_OVERRIDE_END_PAST`). Both need the member's `ETag` (their version, which the
  tier refresh moves too) in `If-Match`, write one `loyalty_tier_changes` row (`OVERRIDE_SET` or
  `OVERRIDE_CLEARED`, from and to the tier in force, with the note and the staff member) and are
  audited. Clearing a member with no override changes nothing.
- **Ledger and redemption lists and exports** (`GET /transactions`, `/redemptions`, each with
  `/export`, and `GET /members/export`, owners and managers, KAN-128). The lists read every
  member's rows newest first by keyset on `(created_at, id)`, with the cursor shape of the member
  history, filtered by local days in a named time zone (`to` inclusive), type, campaign, reward,
  member and the member's name or email. A redemption is a `REDEEM` row, on a reward or as pay
  with points, given back when a row reverses it (the rule the reward caps count by); those given
  back are left out unless asked for. Loyalty may not read orders (ADR 0002), so a redemption
  names its order by id and shows no order number, total or discount, and cannot be filtered by
  location. The lists are plain SQL (`LedgerReports`, `MemberDirectory`) rather than Spring Data
  `Window` queries, because every row needs names from other tables, the member's from the
  identity module's `identity_user_directory` view; only the filters in use reach the SQL, so the
  planner can match them to an index. V424 adds
  `(tenant_id, created_at DESC, id DESC)` on the ledger and the same on `REDEEM` rows only; one
  member's rows use the member's index. `LedgerQueryPlansIT` seeds 6,000 rows, gathers statistics
  and checks that PostgreSQL reads each list from its index without sorting.
- **CSV.** Apache Commons CSV (1.14.1, not managed by the Spring Boot parent) writes RFC 4180 rows
  through a `StreamingResponseBody`, so rows go to the client as the database returns them, in the
  request's tenant, on Spring MVC's async thread. An export holds at most 50,000 rows, the first
  in the list's order, as legacy; narrow the filters for more. A text cell that starts with `=`,
  `+`, `-`, `@`, a tab or a carriage return gets a leading single quote, so a spreadsheet shows it
  as text rather than running a formula; numbers stay numbers. The filters are checked and the
  export audited (`LOYALTY_MEMBERS_EXPORTED`, `LOYALTY_TRANSACTIONS_EXPORTED`,
  `LOYALTY_REDEMPTIONS_EXPORTED`) before the first row is written, so a bad filter is a 400, not a
  broken file. Files are `loyalty-<name>-<UTC date>.csv`, sent with `Cache-Control: no-store`.

### Public program, quotes and member self-service

- **One read of the program.** `ProgramReads` loads the settings (or the defaults, off), the tiers
  members can reach, a customer's standing and the live catalog for the public program, checkout
  quotes and member self-service alike, so the three never disagree. A member's tier is worked out
  from their qualifying points at the time of the read (`Tier.reachedWith`, then `Tier.inForce`
  with any override), not taken from the tier the last refresh stored, so a member who just earned
  sees the tier those points reach. Reward caps, overall and per member, count only redemptions
  that were not given back, in one query per catalog rather than one per reward.
- **Public program** (`GET /api/v1/loyalty/program`, anyone, KAN-122). The terms, the tiers (while
  tiers are on), the rewards on offer and the campaigns running now; empty lists while the program
  is off. Rewards that are paused, outside their dates or sold out are left out; a reward for a
  tier or limited to some locations is listed with that limit. Cached per tenant in the
  `loyalty-programs` Caffeine cache (ADR 0006); every change to the settings, tiers, rewards or
  campaigns evicts it, and the cache's expiry covers a reward or campaign that starts, ends or
  sells out on its own. Browsers may reuse a response for a minute. Known shortcut, as for the
  public locations: the eviction is in-process and may run just before the change commits, so
  another instance, or a read racing the commit, can serve the old program until the expiry.
- **Quotes** (`LoyaltyQuotes`, the module's public API, KAN-122). Loyalty may not read menus, carts
  or prices, so the order and cart module prices the cart and calls `LoyaltyQuotes.quote` from its
  own checkout quote (a later card); loyalty has no HTTP quote endpoint. The caller passes the
  location and its time zone, the priced lines, the subtotal after the coupon, the customer if
  signed in, their choice (one reward or a number of points, never both) and whether this is
  their first order. The quote returns the member's balance and tier, the rewards they may see
  with whether each fits this cart and what it takes off, the pay-with-points limits, what the
  choice takes off, and the earn breakdown on what would be paid. It has no side effects: it makes
  no member and counts nothing. A choice that cannot be used is reported in the selection's
  `error`, and the cart is priced without it; nothing is thrown. Guests earn with no tier, no
  first-order bonus and no campaign that needs a tier, and cannot spend. A member who left earns
  and spends nothing. A program that is off, or limited to other locations, gives nothing. The
  signup bonus is not shown in a quote; it is posted with the member's first earning order
  (KAN-123).
- **Member self-service** (`/api/v1/loyalty/me`, customers only, KAN-125). The balance, its value
  at the block value while paying with points is on, lifetime points, last activity, when the
  balance expires, the tier in force and the next tier with the points still needed; joining and
  leaving; the history; and the catalog with what is unlocked. Membership still starts by itself
  on a customer's first earn or redemption. Leaving sets `left_at`: the balance and history stay,
  but nothing is earned or redeemed until the customer joins again (the order hooks of KAN-123
  check it). A customer may join, or leave, before they ever earn, which makes their member row.
  Joining and leaving are audited. The history is read newest first with Spring Data keyset
  scrolling (`Window`, `ScrollPosition`) on the member's `(created_at, id)` index; the web cursor
  is the last row's time and id in URL-safe Base64, the same shape as the order list's (KAN-97),
  passed back as `cursor` with a `size` of 1 to 100 (20 by default). Staff notes and who made a
  change are never shown.

### Points on orders (KAN-123, KAN-124, BR-015)

The order and payment modules call `LoyaltyOrders`, the module's public API; loyalty never listens
to their events (ADR 0002). Every method is safe to repeat. Loyalty keeps its own record of each
member order in `loyalty_orders` (V442.1): the order, member and location, what was spent and taken
off, the earn breakdown as worked out at placement (`jsonb`, the rules engine's `EarnBreakdown`),
whether it was the member's first order, and a status, `PLACED`, `EARNED` or `REVERSED`. The
order table needs no loyalty columns: the order's discount is the coupon's and loyalty's together,
taken off before tax (BR-017), and loyalty's own record says how much of it was loyalty's.

Wiring (KAN-123/124): checkout prices the order with what a quote says the customer's choice takes
off, writes the order, then calls `place`; if `place` takes off a different amount (the balance or
reward changed in between), the order is rolled back with `LOYALTY_DISCOUNT_CHANGED` (409) and the
customer checks out again. A choice the quote cannot use is priced without it and `place` refuses
it with loyalty's own code. `OrderStatuses` calls `earn` when an online order's payment is
recorded and when a cash order is delivered or picked up, and `cancel` on every cancel, an
abandoned online order included. The payment module calls `refund` from a listener on
`RefundSucceeded` in the settling transaction, so a refund made in Dishpatch and one reported by
the provider both take points back.

- **`place`, at checkout, in the order's transaction** (`Propagation.MANDATORY`, after the order
  row is written). Guests, members who left and locations where the program does not run record
  nothing and spend nothing; for them a choice of points or a reward is an error. For a member it
  makes the member if needed, locks the member's row, locks the chosen reward's row, decides
  whether this is the first order (no `loyalty_orders` row that is not `REVERSED`) under the member
  lock, and then asks `LoyaltyQuotes.quote` with the same request, so the order spends and promises
  exactly what the quote showed. Unlike the quote, a choice that cannot be used is refused with a
  `LoyaltyErrorCode` (422): the pay-with-points codes, `LOYALTY_INSUFFICIENT_POINTS`,
  `LOYALTY_REWARD_AND_POINTS`, `LOYALTY_REWARD_UNAVAILABLE` (the detail says why), and
  `LOYALTY_PROGRAM_OFF`, `LOYALTY_SIGN_IN_REQUIRED` or `LOYALTY_MEMBERSHIP_LEFT`. It posts one
  `REDEEM` row (key: the order) and returns the discount as `Money`, rounded down, for the order
  module to apply through the shared pricing, with the points spent and the promised breakdown.
  Two orders at once from one member take turns on the member lock, so only one can be the first
  order and the second sees the balance the first left; two members at once take turns on the
  reward lock, so the reward's caps count every redemption committed before them.
- **`earn`, when the order earns.** Kept from legacy: an online order earns when it is paid, a cash
  order when it is delivered or picked up; the order module decides which and calls this once.
  Under the order record's lock it posts the promised rows (`EARN`, one `CAMPAIGN_BONUS` per
  campaign), pays the signup bonus with the member's first earning order, pays back points owed,
  refreshes the member's tier (`TierRefresh.refreshMember`) and marks the order `EARNED`, all in
  one transaction. Promised points are kept even if the program changes or is switched off before
  the order earns, and so is the signup bonus offered at placement (`loyalty_orders.signup_bonus`,
  V572, KAN-280). A member who left by then earns nothing and the order stays `PLACED`. An order
  already `EARNED` or `REVERSED` earns nothing more.
- **`cancel` (cancel or abandonment) and `refund(orderId, refundId, refundedShare,
  giveBackSpent)`.** BR-015, changed 2027-01-02: a cancel, an abandonment and a full refund take
  back everything the order earned: its earn, campaign bonuses and the signup bonus if it paid it.
  A partial refund takes the share of each that matches the share of the order's total refunded so
  far, rounded down. `loyalty_orders.refunded_share` (V777) keeps that share, so each refund takes
  only what earlier ones left.
  Spent points (a reward or pay with points) are given back on a cancel, an abandonment or a full
  refund, never on a partial refund. Spent points go back first, so the take-back can use them.
  Each reversal row points at the row it reverses; a cancel's rows name the order as their cause,
  a refund's name the refund. An order partly refunded before it earned earns the rest, and one
  fully refunded never earns. A repeat takes nothing more; a full refund after a partial one gives
  the spent points back, once.
- **Lost dispute (KAN-331).** When Stripe reports a dispute as lost, the payment module counts the
  money as refunded on the order and calls `refund` with the order's new share: points go back as
  after any refund, and the points spent on it stay spent. A dispute that is open or won changes no points. Cash paid back in
  the restaurant is not recorded in the app, so staff take those points back with an adjustment.
- **Points owed.** A take-back never takes the balance below zero: each reversal row records what
  was actually taken, and the rest is added to `loyalty_members.points_owed` (and recorded on the
  order's `points_owed`). The signup bonus is taken back first, so what cannot be covered is
  earned points where possible; any part of the bonus still uncovered is kept apart in
  `loyalty_members.bonus_points_owed`. The next orders that earn post their rows in full and then
  pay back what is owed: earned points first, as `OWED_RECOVERY`, which counts toward the tier
  like the reversed earn it completes, then the bonus part, as a `SIGNUP_BONUS_REVERSAL` with no
  row to point at, which leaves the qualifying points alone as the bonus never counted. Points a
  cancel or refund gives back pay what is owed the same way (KAN-331). The member
  list, a member's page and `/me` show `pointsOwed`. Known shortcut: while points are owed,
  qualifying points still include the earned points that could not be taken back, until earnings
  pay them back.
- **Placing an order twice.** A second `place` for the same order returns what the first recorded
  and spends nothing more; the member lock makes a repeat wait for the first call.
- **Signup bonus.** Paid once per member, with their first order that earns points (key: the
  member), as large as the program offered when that order was placed, and taken back with it. A bonus taken back is not paid again.

### Nightly job (KAN-132)

- At 10:00 UTC, as legacy, the db-scheduler task `loyalty-nightly` schedules one
  `loyalty-nightly-tenant` task per active tenant, keyed by tenant and day, so one tenant's
  failure is retried (with backoff, then kept) without running the others again.
- While the program is on: (1) expire each whole balance with no activity in the expiry period,
  one `EXPIRY` row keyed by member and day; the period is added in calendar months in UTC in the
  query, the same rule as the member's `expiresAt`, and checked again under the member's lock;
  (2) work out every tier again, then clear overrides that have ended and record
  `OVERRIDE_CLEARED` with the note "Override ended" when the tier in force changes; (3) pay each
  live birthday campaign's bonus to members in the program whose birthday is the run's UTC day,
  keyed by campaign, member and year, and only when the member meets the campaign's tier.
  Always: (4) compare every cached balance with the ledger and log any difference as an error.
- Each member is changed in a transaction of its own; failures are counted and logged, the run
  goes on, then fails so the task is retried. Every write is keyed, so a retry changes nothing
  twice.
- Birthdays: users have no birthday, so a member sets month and day on
  `PUT /api/v1/loyalty/me/birthday` (V471), as Toast Loyalty asks guests for month and date only.
  A birthday set less than a day before the run is skipped (Toast also waits a day before a
  birthday reward can be used), February 29 is paid on February 28 in other years, and moving
  the birthday cannot pay a campaign twice in one year. Legacy's nightly order reconcile is not
  carried over: orders call `LoyaltyOrders` when they change (KAN-123/124 wiring).

### Legacy mistakes fixed

| Legacy behaviour | Here | Where |
| --- | --- | --- |
| Duplicate check was a free-text key unique across every tenant | Typed source columns, unique per tenant | V400, this change |
| Tier name and threshold unique in code only, open to races | Unique indexes among tiers that are not archived | V400, this change |
| A tier override pointing at a deactivated tier showed the member no tier | Falls back to the tier the member's points reach | `Tier.inForce`, this change |
| A birthday bonus, signup bonus or adjustment did not count as activity, so it expired the next night | Every bonus and adjustment restarts the expiry clock | `LedgerEntry.Type`, this change |
| A birthday could be set or changed to today and paid at once | A birthday set in the last day is skipped, and each campaign pays once a year | `LoyaltyNightly` (KAN-132) |
| Deleting a tier nulled members' references and wrote two audit rows | Tiers are archived, never deleted; one audit row per change | V400, `TierRefresh` (KAN-130) |
| The tier refresh after a tier change was fire-and-forget | A db-scheduler task, retried and kept on failure | `RetierTask` (KAN-130) |
| Stats counted UTC days and dropped the `to` day | Local days in the caller's time zone, `to` inclusive | `LoyaltyStats` (KAN-126) |
| Active members counted members who only lost points | Only earning, bonuses, adjustments and spending count | `LoyaltyStatsQueries` (KAN-126) |
| A balance could be changed by a stale save of the user row | Balance columns are read-only to JPA; one conditional statement moves them | `LoyaltyMember`, `MemberBalances`, this change |
| Reward caps counted reversed redemptions, and two checkouts at once could both buy the last one | `Reward.Check` takes only redemptions that were not reversed; placement locks the reward before counting | `ProgramReads` (KAN-122), `LoyaltyOrderService` (KAN-124) |
| Without a location, the member catalog hid every reward limited to some locations | Listed and marked as limited to some locations; hidden only at a location it is not offered at | `Reward.refusal`, `LoyaltyMembership` (KAN-125) |
| The quote and the member catalog counted redemptions with one query per reward | One query per catalog | `ProgramReads` (KAN-122) |
| First-order bonus counted before the order existed and outside any lock, so two orders could both get it | Decided under the member's row lock at placement | `LoyaltyOrderService` (KAN-123) |
| The signup bonus stayed when the order that paid it was cancelled | Posted with the order, reversed with it | `LoyaltyOrderService` (KAN-124) |
| A partial refund took back a share of points by the order total, tip and fees included | A share by the order total, each row rounded down, never more than once over several refunds (BR-015) | `LoyaltyOrderService`, V777 (KAN-124) |
| The nightly reconcile reversed a partial refund before crediting, so an order refunded before it earned still earned | A partial refund before the order earned leaves it the rest; a full one means it never earns | `LoyaltyOrderService` (KAN-124) |
| A take-back stopped at the balance and the rest was lost | The rest is owed and paid back from later earnings | `LoyaltyOrderService`, V442.1 (KAN-124) |
| Searches did not escape `%` and `_`; a date-only `to` filter dropped that day | Escaped (rewards and campaigns, KAN-129, KAN-131; members, KAN-127); `to` is an inclusive date | KAN-126, KAN-127 |
| A reward that had been used was archived but one never used was deleted | Always archived; restore brings it back paused | `LoyaltyRewards`, `LoyaltyCampaigns` |

## Consequences

- A retried order or payment hook cannot award or spend points twice, and two redemptions against
  one balance cannot overspend it; `LoyaltyLedgerIT` races both on two threads. `LoyaltyOrdersIT`
  races two placements against one balance, two first orders and two members for a reward's last
  redemption, and covers earning, BR-015 take-backs and points owed.
- The table-driven tests per rule and for the rules together (`EarnRulesTest`, `CampaignTest`,
  `RewardTest`, `ProgramTermsTest`, `TierTest`) pin the rounding; JaCoCo holds `loyalty.domain`
  to 90% line coverage.
- Ledger rows, and so the members and tenants they belong to, cannot be deleted. Test tenants that
  post points stay in the test database.
- Changing a rounding rule is a change to one rule class, this record and its test rows. Removing
  the append-only trigger, or the conditional update, would need a new ADR.
