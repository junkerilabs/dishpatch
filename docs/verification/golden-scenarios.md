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
- **When they run.** Each area's parameterized test is added by the story that builds the area,
  listed below. Until then the rows are reviewed data, as ADR 0010 allows.

## Pricing, tax, tips, delivery fees and coupons (KAN-191)

| File | Rows | What it pins | Run by |
| --- | --- | --- | --- |
| `pricing/line-items.csv` | 12 | Unit price is the item price plus its chosen modifiers' prices; line total is unit price times quantity | KAN-93 |
| `pricing/minimum-order.csv` | 8 | Pickup and delivery minimums, each falling back to the shared minimum; equal to the minimum is enough | KAN-95 |
| `pricing/order-totals.csv` | 8 | Total is subtotal plus tax, service fee, delivery fee and tip, less the discount | KAN-93 |
| `pricing/order-quotes.csv` | 8 | A whole order with no coupon: tax on the subtotal only, service fee on every order, delivery fee on delivery only | KAN-93 |
| `tax/tax.csv` | 11 | Tax is the subtotal times the location's tax rate | KAN-93 |
| `tips/tips.csv` | 8 | A missing tip is zero; any tip of zero or more is kept as given; a negative tip is refused | KAN-93, KAN-95 |
| `delivery-fees/delivery-fees.csv` | 6 | In-house delivery charges the location's flat fee; pickup pays none; delivery is refused where the location does not deliver | KAN-93 |
| `coupons/discounts.csv` | 22 | Percentage, fixed amount, spend x get y and free item discounts, the maximum discount, and never more than the subtotal | KAN-100 |
| `coupons/eligibility.csv` | 25 | Which coupons an order may use: status, dates, uses left, location, targeted customers, guests, per-customer limits and the coupon's minimum order | KAN-100 |

The eligibility rows run with the clock at `2027-03-15T12:00:00-04:00`. In `locations` and
`customers`, `any` means the coupon is not limited, and the other values say whether this order's
location or customer is on the coupon's list.

Rules these rows keep that are easy to miss:

- One coupon per order; coupons do not stack.
- The location's minimum order is checked on the subtotal before the coupon.
- The service fee, the delivery fee and the tip are not taxed, and the coupon never reduces them.
- A free item coupon takes off one of that item at its base price; its modifiers are still
  charged.
- The coupon's maximum discount caps every coupon type, not only percentages.

DoorDash delivery quotes are deferred with KAN-206, so the delivery fee rows cover in-house
delivery only.

### Waiting on the product owner

These rows are left out until their question is answered, as ADR 0010 requires. The decision log
entry holds the legacy value for each.

| Entry | What it holds back |
| --- | --- |
| [BR-011](business-rules-log.md#br-011-percentage-coupons-round-down-to-the-cent) | Percentage discounts that do not come to whole cents |
| [BR-013](business-rules-log.md#br-013-tax-rounding-mode) | Tax that does not come to whole cents |
| [BR-017](business-rules-log.md#br-017-tax-is-charged-on-the-subtotal-before-the-coupon) | Any order with both a coupon and tax |
| [BR-018](business-rules-log.md#br-018-prices-never-include-tax) | Prices that include tax |
| [BR-019](business-rules-log.md#br-019-tips-with-fractions-of-a-cent) | Tips with fractions of a cent |

### Rounding and money for the owner to confirm

- **Coupons** round down to the cent today (BR-011).
- **Tax** is not rounded until it is saved, and is then rounded half away from zero (BR-013).
- **Totals** are added up from unrounded tax and saved rounded on their own, so the saved parts
  can be a cent away from the saved total (BR-013).
- **Tips** are kept as sent, even past two decimals (BR-019).
- **Card payments** charge the saved total in cents.
- **Amounts** are worked out in decimal throughout and saved with two decimals.
