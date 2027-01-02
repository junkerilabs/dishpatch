# Golden scenarios

Golden scenarios pin business outcomes (amounts, states, points and times) so the new backend
keeps the legacy rules or changes them only through the
[business-rules decision log](business-rules-log.md). How they work is set by
[ADR 0010](../decisions/0010-verification-strategy.md) and
[ADR 0015](../decisions/0015-golden-scenarios-without-capture.md). This page lists the scenario
files and what each holds.

Expected values come from the legacy tests where one asserts the value, and otherwise from the
legacy code at commit `4a4a7a74db85da8fa7b82e856b8327274ad956bb`. Each row's `source` column
names which. No row holds real customer data.

## How the files are written

- **Place.** One folder per business area under `src/test/resources/scenarios/`; the folder is the
  area tag.
- **Format.** CSV with a header row, read by JUnit's `@CsvFileSource(numLinesToSkip = 1)`. Every
  file starts with `scenario` (a unique id), `description` and `verdict`, and ends with `source`.
- **Money** is a decimal string with its scale (`12.50`), read as `BigDecimal`. Tax rates are
  fractions (`0.08` is 8 percent). Times are ISO-8601 with an offset.
- **Empty cells** mean the setting is not set, as a null would be in the database.
- **Outcomes.** A row that can be refused has an `outcome` column: `ACCEPTED`, or `REJECTED_`
  and the business reason, such as `REJECTED_BELOW_MINIMUM`. The new API's error format is not
  compared with legacy, only whether the request is accepted and why not.
- **Verdict.** `keep` means the new backend must give the legacy result. A row that expects
  something else is `fix` or `redesign`, adds `legacy_value`, `reason` and `decision` columns, names its
  approved decision log entry in its description, and its test carries
  `@Tag("corrected-expectation")`.
- **New behaviour.** A row for something legacy did not have has the verdict `new`, and its `source`
  is the card that asked for it.
- **When they run.** Each area's parameterized test is added by the story that builds the area,
  listed below. Until then the rows are reviewed data, as ADR 0010 allows.

## Pricing, tax, tips, delivery fees and coupons (KAN-191)

| File | Rows | What it pins | Run by |
| --- | --- | --- | --- |
| `pricing/line-items.csv` | 12 | Unit price is the item price plus its chosen modifiers' prices; line total is unit price times quantity | KAN-93 |
| `pricing/minimum-order.csv` | 8 | Pickup and delivery minimums, each falling back to the shared minimum; equal to the minimum is enough | KAN-95 |
| `pricing/order-totals.csv` | 8 | Total is subtotal plus tax, restaurant fee, delivery fee and tip, less the discount | KAN-93 |
| `pricing/order-quotes.csv` | 8 | A whole order with no coupon: tax on the subtotal only, restaurant fee on every order, delivery fee on delivery only | KAN-93 |
| `pricing/order-quotes-corrected.csv` | 1 | Tax on what is left after the store's coupon ([BR-017](business-rules-log.md#br-017-tax-is-charged-on-the-subtotal-before-the-coupon)) | KAN-93 |
| `pricing/staff-discounts.csv` | 8 | A staff discount as a percent or an amount, each alone and after a coupon: before tax, rounded down, never more than is left | KAN-376 |
| `tax/tax.csv` | 13 | Tax is the subtotal times the location's tax rate, rounded once to the cent, half up | KAN-93 |
| `tips/tips.csv` | 8 | A missing tip is zero; a tip of zero or more in whole cents is kept as given; a negative tip is refused | KAN-93, KAN-95 |
| `tips/tips-corrected.csv` | 1 | A tip with more than two decimals is refused ([BR-019](business-rules-log.md#br-019-tips-with-fractions-of-a-cent)) | KAN-93, KAN-95 |
| `delivery-fees/delivery-fees.csv` | 6 | In-house delivery charges the location's flat fee; pickup pays none; delivery is refused where the location does not deliver | KAN-93 |
| `coupons/discounts.csv` | 21 | Percentage, fixed amount, spend x get y and free item discounts, the maximum discount, and never more than the subtotal | KAN-100 |
| `coupons/discounts-corrected.csv` | 4 | A coupon that takes nothing off is refused, not accepted for $0 ([BR-024](business-rules-log.md#br-024-a-zero-discount-coupon-spends-a-limited-use)) | KAN-264 |
| `coupons/eligibility.csv` | 25 | Which coupons an order may use: status, dates, uses left, location, targeted customers, guests, per-customer limits and the coupon's minimum order | KAN-100 |

The eligibility rows run with the clock at `2027-03-15T12:00:00-04:00`. In `locations` and
`customers`, `any` means the coupon is not limited, and the other values say whether this order's
location or customer is on the coupon's list.

Rules these rows keep that are easy to miss:

- One coupon per order; coupons do not stack.
- The location's minimum order is checked on the subtotal before the coupon.
- The restaurant fee, the delivery fee and the tip are not taxed, and the coupon never reduces them.
- A free item coupon takes off one of that item at its base price; its modifiers are still
  charged.
- The coupon's maximum discount caps every coupon type, not only percentages.

DoorDash delivery quotes are deferred with KAN-206, so the delivery fee rows cover in-house
delivery only.

### Decided by the product owner

The product owner answered the held questions on 2026-12-19, and their rows are now in the files.
Rows that differ from legacy are `fix` rows in the matching `-corrected.csv` file and name their entry.

| Entry | Rows |
| --- | --- |
| [BR-011](business-rules-log.md#br-011-percentage-coupons-round-down-to-the-cent) | `coupon-discount-23`: percentage discounts keep rounding down to the cent |
| [BR-013](business-rules-log.md#br-013-tax-rounding-mode) | `tax-12`, `tax-13`: tax is rounded once to the cent, half up |
| [BR-017](business-rules-log.md#br-017-tax-is-charged-on-the-subtotal-before-the-coupon) | `quote-09`: tax is charged on what is left after the store's coupon |
| [BR-018](business-rules-log.md#br-018-prices-never-include-tax) | None: every row is priced before tax, and there is no tax-inclusive setting |
| [BR-019](business-rules-log.md#br-019-tips-with-fractions-of-a-cent) | `tip-09`: a tip with more than two decimals is refused |

### Rounding and money

- **Coupons** round down to the cent (BR-011).
- **Tax** is rounded once to the cent, half up (BR-013).
- **Totals** are added up from the rounded parts, so the saved parts always add up to the saved
  total and to the card charge (BR-013).
- **Tips** must be in whole cents (BR-019).
- **Card payments** charge the saved total in cents.
- **Amounts** are worked out in decimal throughout and saved with two decimals.

## Refunds, order states and business hours (KAN-192)

| File | Rows | What it pins | Run by |
| --- | --- | --- | --- |
| `refunds/amount-refunds.csv` | 19 | Full and partial refunds: only paid online orders, whole cents, never more than what is left, and the payment status after | KAN-116 |
| `refunds/item-refunds.csv` | 17 | Refunds by item: each line's share of tax and discounts, rounded so refunding in steps gives the same total as all at once, and the refused selections | KAN-116 |
| `order-states/staff-transitions.csv` | 90 | Every status change staff can make, for delivery and pickup orders | KAN-98 |
| `order-states/for-here-transitions.csv` | 60 | Every status change staff can make for an order to eat in, which legacy did not have | KAN-366 |
| `kitchen/tickets.csv` | 27 | What each kitchen screen shows after lines done, start, bump, recall and cancel, which legacy did not have | KAN-370, KAN-383 |
| `order-states/unpaid-online-orders.csv` | 2 | An online order with a pending payment can be cancelled, and a paid one confirmed | KAN-98, KAN-112 |
| `order-states/unpaid-online-orders-corrected.csv` | 3 | An online order whose payment is not paid cannot be confirmed or moved forward ([BR-023](business-rules-log.md#br-023-staff-can-move-an-unpaid-online-order-forward)) | KAN-98, KAN-112 |
| `order-states/customer-cancel.csv` | 12 | A customer can cancel only a pending or confirmed order | KAN-98 |
| `order-states/abandoned-orders.csv` | 11 | Unpaid online orders older than the limit are cancelled, unless the payment provider says the payment succeeded or is still going through | KAN-108 |
| `business-hours/open-now.csv` | 28 | Whether a location takes orders now: its hours in its own time zone, the last order buffer, late hours past midnight and the days the clocks change | KAN-75 |
| `business-hours/open-now-corrected.csv` | 5 | Days with no hours, late hours that belong to the day they started on, and a 00:00 close ([BR-009](business-rules-log.md#br-009-a-location-with-no-hours-is-open-all-the-time), [BR-020](business-rules-log.md#br-020-late-hours-after-midnight-are-judged-by-the-next-days-hours), [BR-021](business-rules-log.md#br-021-closing-at-midnight-with-a-last-order-time-opens-nearly-all-day)) | KAN-75 |

How to read these files:

- **Item refunds.** `order_lines` lists each line as `id:quantity x unit price`, separated by
  `;`. `already_refunded_units` and `selection` list `id:units`. `already_refunded_by_items` is
  the money earlier item refunds paid out. The `expected_line`, `expected_tax_share` and
  `expected_discount_share` columns are filled when one line is refunded.
- **Unpaid online orders.** `staff-transitions.csv` covers orders whose payment is settled or
  that are paid in person. `unpaid-online-orders.csv` and its corrected file add the payment status for online orders
  that are not paid yet, using the legacy values `pending`, `paid` and `failed`.
- **Abandoned orders.** The rows run with a limit of 720 minutes, the legacy default, and
  `age_minutes` is how old the order is when the job runs. `provider_payment_status` is what the
  payment provider reports, and `none` means no payment was started.
- **Business hours.** Each row runs with the clock at `check_time`, so it asks "is the location
  open now". `weekly_hours` lists only the days the row checks. `local_time` is `check_time` in
  the location's time zone, written out for the reader. An empty buffer means the setting is not
  set, which is 30 minutes.

Rules these rows keep that are easy to miss:

- An item refund never includes the service fee, the delivery fee or the tip. Only a full refund
  or an amount refund pays those back.
- The last units of an order land exactly on the subtotal plus tax less discounts, less what
  earlier item refunds paid.
- A delivery order can skip steps, such as confirmed straight to delivered, but never goes back.
  Delivered, picked up and cancelled are final.
- An order that has been out for delivery can still be cancelled.
- The last order time is the close time less the buffer, and an order at exactly that minute is
  taken.

Loyalty points after a refund are left out with loyalty (KAN-12, BR-015). Coupon use after a
refund (BR-014: a cancel or a full refund gives the use back, a partial refund keeps it) is
pinned by KAN-103 and KAN-116 when they build coupon release.

### Decided by the product owner (KAN-192)

The product owner answered or approved these entries on 2026-12-19.

| Entry | Rows |
| --- | --- |
| [BR-008](business-rules-log.md#br-008-a-missing-time-zone-means-americanew_york) | None: a location cannot be saved without a time zone, so every row names one |
| [BR-009](business-rules-log.md#br-009-a-location-with-no-hours-is-open-all-the-time) | `hours-29`: a day with no hours set is closed |
| [BR-014](business-rules-log.md#br-014-coupon-use-after-a-refund) | None yet; see above |
| [BR-020](business-rules-log.md#br-020-late-hours-after-midnight-are-judged-by-the-next-days-hours) | `hours-30`, `hours-31`: hours after midnight belong to the day they started on |
| [BR-021](business-rules-log.md#br-021-closing-at-midnight-with-a-last-order-time-opens-nearly-all-day) | `hours-32`, `hours-33`: a 00:00 close is the end of the day |
| [BR-022](business-rules-log.md#br-022-closed-for-today-follows-the-servers-date) | None: each row runs with the clock at the time checked, so the server's zone cannot change it |
| [BR-023](business-rules-log.md#br-023-staff-can-move-an-unpaid-online-order-forward) | `unpaid-01` to `unpaid-05` |

## Menu (KAN-91)

| File | Rows | What it pins | Run by |
| --- | --- | --- | --- |
| `menu/public-menu.csv` | 10 | Which items a location's public menu shows, at what price and availability: shared items with location price and visibility overrides, items for one location only, hidden items and items sold out for a while | KAN-91 |

Each row sets up one item and at most one override for location A, then reads the public menu of
locations A and B. Rows whose `source` names the Dec 19 menu decision pin behaviour the product
owner approved for the new backend (both menu models), not a legacy result. The public menu
shows availability as `available`: `AVAILABLE` reads as `true`, and `SOLD_OUT` as `false` with
`soldOutUntil` set when the row sells the item out for a while.

## Sign-in (KAN-68)

| File | Rows | What it pins | Run by |
| --- | --- | --- | --- |
| `auth/passwords.csv` | 4 | At least 8 characters; no password is refused; 72 characters is still accepted | KAN-68 |
| `auth/passwords-corrected.csv` | 6 | Length rules instead of composition rules: any symbol, plain passphrases and emoji are accepted; more than 72 bytes is refused, counting two bytes for an accented letter ([BR-003](business-rules-log.md#br-003-password-rules)) | KAN-68 |
| `auth/sign-up-role.csv` | 1 | A sign-up without a role field creates a customer | KAN-68 |
| `auth/sign-up-role-corrected.csv` | 4 | A sign-up that sends a role field is refused instead of quietly creating a customer ([BR-005](business-rules-log.md#br-005-sign-up-accepts-a-role-field-and-ignores-it)) | KAN-68 |

The legacy service has no account lockout, so lockout has no golden rows; `SignInIT` tests it.
The leaked-password check is new too and is tested in `PasswordPolicyTest`.

## Loyalty (KAN-133)

| File | Rows | What it pins | Run by |
| --- | --- | --- | --- |
| `loyalty/earn.csv` | 14 | An order earns a whole point per dollar paid after the coupon and the loyalty discount, rounded down; the tier multiplies it while tiers are on; the best multiplier campaign compounds with the tier; item bonuses pay per unit; a first-order bonus pays only on the first order | KAN-133 |
| `loyalty/pay-with-points.csv` | 7 | Points pay in whole blocks, up to the percent cap of the subtotal after the coupon and the balance; below one block or the minimum pays nothing; the value is rounded down to the cent | KAN-133 |
| `loyalty/reward-discounts.csv` | 7 | An amount off, a percent off rounded down and capped by its maximum, and one free item at its base price; never more than the subtotal after the coupon | KAN-133 |

`LoyaltyScenarioTest` runs all three through the rules engine, the program's terms and the reward
rules. What a refund takes back is decided by
[BR-015](business-rules-log.md#br-015-loyalty-points-after-a-partial-refund) (a refund takes back the matching share of what the order earned; spent points
come back only on a cancel or full refund; what the balance cannot cover is owed), which departs
from legacy's proportional take-back; `LoyaltyOrdersIT` pins it against the ledger. Loyalty
discounts come off before tax, as decided for coupons ([BR-017](business-rules-log.md#br-017-tax-is-charged-on-the-subtotal-before-the-coupon)).
