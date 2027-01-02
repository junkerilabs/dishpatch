# Business-rules decision log

This log records every legacy business rule that the new backend does not simply keep: confirmed
bugs it fixes, behaviour it changes on purpose, and open questions. It is the log named in
[ADR 0010](../decisions/0010-verification-strategy.md). A golden scenario or a test may expect a
business outcome (an amount, a state, points or a time) different from the legacy backend only
when it points to an entry here that the product owner has approved. Redesigned API shapes, error
formats and status codes are not compared with legacy and need no entry.

Rules that are kept as they are, and the wider review of the legacy code, are in the
[legacy review](../legacy-review.md). The legacy tests that found most of these entries are
triaged in [legacy test triage](legacy-test-triage.md).

## How entries work

- **Kind.** `fix` means the legacy behaviour is a bug. `change` means the behaviour works as
  written but the new backend does it differently on purpose. `question` means the right
  behaviour is not yet known.
- **Status.** `proposed` until the product owner decides; then `approved`, `rejected` (the
  legacy behaviour is kept) or `answered` for a question, with the date. `deferred` means the
  decision waits on another story.
- **Evidence.** The legacy file that shows the behaviour, at legacy commit
  `4a4a7a74db85da8fa7b82e856b8327274ad956bb`. Test titles are quoted where a test asserts it.
- **Story.** The story that builds the new behaviour and adds the test that pins it.
- **Recommendation.** Our proposal for the product owner, read against the legacy code:
  `Keep` (the new backend behaves like legacy), `Fix` (legacy is wrong; the line says what is
  right), `Drop` (no longer needed) or `Defer` (waits on another story's decision), with the
  legacy lines it rests on. A recommendation is not a decision; the status changes only when the
  product owner decides.

An entry is never deleted. When a decision changes, the entry gets a new status line.

## Recommendations at a glance

Read against legacy commit `4a4a7a7` on 2026-12-18: 17 Fix, 5 Keep, 0 Drop and 1 Defer. Each
entry below gives the reason and the legacy lines. The product owner approved all 23 as
recommended on 2026-12-19, keeping the 8-character password minimum for now (BR-003) and BR-015
on hold until loyalty returns.

| Entry | Recommendation | Decision |
| --- | --- | --- |
| BR-001 | Fix | Approved |
| BR-002 | Fix | Approved |
| BR-003 | Fix | Approved |
| BR-004 | Fix | Approved |
| BR-005 | Fix | Approved |
| BR-006 | Fix | Approved |
| BR-007 | Fix | Approved |
| BR-008 | Fix | Approved |
| BR-009 | Fix | Answered |
| BR-010 | Keep | Answered |
| BR-011 | Keep | Answered |
| BR-012 | Fix | Approved |
| BR-013 | Fix | Answered |
| BR-014 | Keep | Answered |
| BR-015 | Defer | Approved |
| BR-016 | Keep | Answered |
| BR-017 | Fix | Answered |
| BR-018 | Keep | Answered |
| BR-019 | Fix | Answered |
| BR-020 | Fix | Approved |
| BR-021 | Fix | Approved |
| BR-022 | Fix | Approved |
| BR-023 | Fix | Answered |
| BR-024 | Fix | Approved |

## Entries

### BR-001: Location list ignores the city and state filters

- **Kind:** fix
- **Status:** approved (2026-12-19)
- **Legacy behaviour:** `GET /v1/locations?city=…&state=…` returns every location. The legacy
  tests say so in their titles, "should return all locations when city filter is provided
  (filtering not implemented)", and the admin test "should filter locations by city" only checks
  that the result is a list.
- **Evidence:** `integration/location.integration.test.ts`, `integration/admin.integration.test.ts`
- **New behaviour:** the filters narrow the list, or the endpoint does not accept them. A filter
  the API accepts must work.
- **Story:** KAN-74
- **Recommendation (2026-12-18):** Fix: the new list endpoint takes no city or state filter, because no screen in the UI flow map uses one; a filter is added with the screen that needs it. Legacy reads no query at all: `controllers/location.controller.ts:18-30` calls `getAllLocations()` (`services/location.service.ts:119-123`), which returns every active location.

### BR-002: Menu reads for an unknown location return an empty menu

- **Kind:** fix
- **Status:** approved (2026-12-19)
- **Legacy behaviour:** the public menu and category reads answer `200` with an empty list for a
  location that does not exist ("should return empty array for non-existent location"). The
  location endpoints answer `404` for the same id.
- **Evidence:** `integration/menu.integration.test.ts`
- **New behaviour:** `404` problem details for an unknown or inactive location, the same as the
  location endpoints. An existing location with no items still returns an empty list.
- **Story:** KAN-86
- **Recommendation (2026-12-18):** Fix: answer `404` for an unknown or inactive location, as the entry says. Legacy returns an empty list on purpose (`services/menu.service.ts:71-75`), and the category list does no location check at all (`services/menu.service.ts:144-146`).

### BR-003: Password rules

- **Kind:** fix
- **Status:** approved (2026-12-19). The product owner keeps the 8-character minimum for now, because the service stores no payment or card details; raising it to 15 is revisited as security needs grow.
- **Legacy behaviour:** a password must contain an upper-case letter, a lower-case letter, a
  digit and one of only seven symbols (`@$!%*?&`), so `Password123#` is refused. There is no
  maximum length, while bcrypt uses only the first 72 bytes, so two long passwords that share
  their first 72 bytes are the same password. The hashing helper also hashes an empty string.
- **Evidence:** `utils/password.util.ts`, `validators/auth.validator.ts`, and their tests
- **New behaviour:** length rules instead of composition rules, as NIST SP 800-63B recommends:
  a minimum length, and a maximum checked in bytes so the whole password is always used. Any
  character is allowed. The encoder refuses an empty password. The exact limits are part of the
  approval.
- **Story:** KAN-56, KAN-58, KAN-62
- **Recommendation (2026-12-18):** Fix: approve what KAN-56 already built on main (#38): at least 8 characters, at most 72 UTF-8 bytes, any character, and leaked passwords refused. Legacy composition rules are `validators/auth.validator.ts:11-19` (repeated at 89-97 and 107-115) and `utils/password.util.ts:50`. Open point: NIST SP 800-63B-4 section 3.1.1.2 asks for at least 15 characters when a password is the only sign-in factor, and 8 only with a second factor.

### BR-004: An invalid token lifetime setting silently becomes 15 minutes

- **Kind:** fix
- **Status:** approved (2026-12-19)
- **Legacy behaviour:** when the access token lifetime setting cannot be parsed, the token
  helper quietly uses 15 minutes.
- **Evidence:** `utils/jwt.util.ts`
- **New behaviour:** an invalid lifetime stops the application at startup with a message naming
  the setting, like every other invalid setting (KAN-46).
- **Story:** KAN-55
- **Recommendation (2026-12-18):** Fix: approve what KAN-55 already built on main (#37): the access token lifetime is a validated setting (1 minute to 1 hour, default 15 minutes) and a bad value stops startup. Legacy falls back silently at `utils/jwt.util.ts:112-114`.

### BR-005: Sign-up accepts a role field and ignores it

- **Kind:** fix
- **Status:** approved (2026-12-19)
- **Legacy behaviour:** the sign-up validator accepts a `role` field, and the service then always
  creates a customer. A client sending `role` gets no error and a different result from the one
  it asked for.
- **Evidence:** `validators/auth.validator.ts`, `services/auth.service.ts`
- **New behaviour:** sign-up has no role field; an unknown field is refused with `400`, which
  is the general JSON rule from KAN-37.
- **Story:** KAN-58
- **Recommendation (2026-12-18):** Fix: sign-up has no role field, and unknown JSON fields are already refused on main (`fail-on-unknown-properties: true` in `application.yml`). Legacy accepts `role` at `validators/auth.validator.ts:41-44` and always creates a customer at `services/auth.service.ts:74`.

### BR-006: Any manager or admin can create a payment for any order in the brand

- **Kind:** fix
- **Status:** approved (2026-12-19)
- **Legacy behaviour:** creating a payment intent checks only that a staff caller is a manager or
  admin of the brand, not that a manager runs the order's location. The intent is then created
  with the staff member as the payer, so the staff member's saved Stripe customer is attached to
  the customer's order.
- **Evidence:** `services/payment.service.ts`
- **New behaviour:** a customer pays for their own orders. Staff may take a payment only for an
  order at a location they manage (admins: any location in the brand), and the payer is the
  order's customer or a guest, never the staff member.
- **Story:** KAN-111; authorization cases in KAN-119. Saved payment methods follow it in KAN-113 (deferred)
- **Recommendation (2026-12-18):** Fix: a security bug. Legacy lets any brand manager or admin pay for any order (`services/payment.service.ts:63-68`) and makes the staff member the payer, so the staff member's saved Stripe customer is attached (`services/payment.service.ts:181-182`).

### BR-007: Managers can read and cancel orders at locations they do not manage

- **Kind:** fix
- **Status:** approved (2026-12-19)
- **Legacy behaviour:** the order endpoints pass a user id only for customers, so a manager can
  read, and cancel, any order in the brand. The live order feed already limits managers to their
  own locations ("gives managers only locations they manage"), so the two disagree.
- **Evidence:** `controllers/order.controller.ts`, `services/order.service.ts`
- **New behaviour:** managers see and change orders only at locations they manage, in every
  endpoint and in the live feed. Admins see the whole brand.
- **Story:** KAN-97, KAN-98; authorization matrix in KAN-68 and KAN-109. The live feed follows it in KAN-107 (deferred)
- **Recommendation (2026-12-18):** Fix: a security bug. Legacy passes a user id only for customers (`controllers/order.controller.ts:156-159`), while the live feed already limits managers to their locations (`controllers/order.controller.ts:410-417`).

### BR-008: A missing time zone means America/New_York

- **Kind:** fix
- **Status:** approved (2026-12-19)
- **Legacy behaviour:** when a location has no time zone, hours, order times and "open now" are
  worked out in America/New_York.
- **Evidence:** `services/location.service.ts`, `services/locationHours.service.ts`,
  `services/order.service.ts`
- **New behaviour:** a location's time zone is required and stored as an IANA zone id. There is
  no default zone anywhere in the code.
- **Story:** KAN-73, KAN-75
- **Recommendation (2026-12-18):** Fix: a required IANA zone and no default. Legacy falls back to America/New_York in five places: `services/location.service.ts:533` and `:571`, `services/locationHours.service.ts:217` and `:247`, `services/order.service.ts:1777`.

### BR-009: A location with no hours is open all the time

- **Kind:** question
- **Status:** answered (2026-12-19): closed. A day with no hours row is closed.
- **Legacy behaviour:** when no opening hours are set for a location, it counts as open 24 hours
  a day, every day, and takes orders.
- **Evidence:** `services/locationHours.service.ts`
- **Question:** should a location with no hours be open all the time, or closed until hours are
  set? Closed is the safer default for a new location.
- **Story:** KAN-75
- **Recommendation (2026-12-18):** Fix: answer the question with closed: a day with no hours row is closed, and a location with no hours takes no orders until hours are set. Legacy is open all day whenever the current day has no row (`services/locationHours.service.ts:223`), so a location with hours only on weekdays is open all of Saturday, not only a brand-new location.

### BR-010: Menu categories with no location

- **Kind:** question
- **Status:** answered (2026-12-19): keep brand-wide categories.
- **Legacy behaviour:** a category may have no location, and then it shows on the menu of every
  location in the brand.
- **Evidence:** `repositories/CategoryRepository.ts`
- **Question:** keep brand-wide categories, or make every category belong to one location?
- **Story:** KAN-85
- **Recommendation (2026-12-18):** Keep: brand-wide categories stay. Admins create them on purpose (`location_id` is optional in `validators/menu.validator.ts:13` and nullable in `models/Category.model.ts:56-58`), and a chain can share categories such as Drinks across locations (`repositories/CategoryRepository.ts:23`). Each item still belongs to one location.

### BR-011: Percentage coupons round down to the cent

- **Kind:** question
- **Status:** answered (2026-12-19): keep rounding down to the cent.
- **Legacy behaviour:** a percentage discount is rounded down to the cent ("rounds percentage
  discounts down to the cent"), so the customer never gets the extra half cent.
- **Evidence:** `services/coupon.service.ts`
- **Question:** keep rounding down, or round half up? Tax rounding is still open (BR-013). The
  golden pricing scenarios pin whichever is chosen.
- **Held scenario:** 15 percent off 23.99 gives 3.59 in legacy (3.5985 rounded down); round half
  up would give 3.60. The coupon scenarios keep this row out until this is answered.
- **Story:** KAN-100; scenarios in KAN-191
- **Recommendation (2026-12-18):** Keep: round percentage discounts down to the cent. It is deliberate and tested in legacy (`services/coupon.service.ts:827-829`), it never gives more than the advertised percent, and the gap is under a cent. The held 23.99 at 15 percent row can then go in at 3.59.

### BR-012: Free text is stripped of HTML on input

- **Kind:** change
- **Status:** approved (2026-12-19)
- **Legacy behaviour:** order free text (special instructions, drop-off and driver notes, and a
  guest's name and phone) has anything between `<` and `>` removed before it is saved, so an
  instruction such as `<no onions>` is saved as an empty string.
- **Evidence:** `utils/sanitize.util.ts`, used by `services/order.service.ts`
- **New behaviour:** text is saved as the user typed it, and is escaped where it is shown: in
  email templates, receipts and the UI. Null bytes and control characters are still refused at
  validation. This keeps what customers typed and protects every output rather than one input.
- **Story:** KAN-40, KAN-61, KAN-135
- **Recommendation (2026-12-18):** Fix: save text as typed and escape it where it is shown, as the entry says. Legacy strips anything between `<` and `>` (`utils/sanitize.util.ts:13`) from guest details and notes (`services/order.service.ts:215-229`), which loses what customers typed and protects only one input.

### BR-013: Tax rounding mode

- **Kind:** question
- **Status:** answered (2026-12-19): round tax once to the cent, half up, and add the total up from the rounded parts.
- **Question:** which rounding mode does tax use? Moved here from the legacy review.
- **Legacy behaviour:** tax is worked out unrounded (subtotal times tax rate) and the total is
  added up from that unrounded tax. Each amount is rounded only when it is saved, by the
  database's two-decimal column, which rounds half away from zero. Tax and total are rounded
  separately, so the saved parts of an order can differ from its saved total by a cent. Stripe
  is charged the saved total in cents.
- **Evidence:** `services/OrderCalculationService.ts`, `models/Order.model.ts` (`DECIMAL(10, 2)`),
  `services/stripe.service.ts` (`dollarsToCents`)
- **Held scenarios:** 7 percent of 12.50 is 0.875 (legacy saves 0.88); 8 percent of 23.99 is
  1.9192 (legacy saves 1.92). The tax scenarios hold only rates and subtotals that come to whole
  cents until this is answered.
- **Story:** KAN-93; scenarios in KAN-191
- **Recommendation (2026-12-18):** Fix: round tax once to the cent, half up (the same result as the legacy database column for positive amounts), and add the total up from the rounded parts, so the saved parts always add to the saved total and to the Stripe charge. Legacy adds the total from unrounded tax (`services/OrderCalculationService.ts:152-162`) and rounds each column separately on save (`models/Order.model.ts:300-316`). The held rows then become 0.88 and 1.92.

### BR-014: Coupon use after a refund

- **Kind:** question
- **Status:** answered (2026-12-19): a cancel or a full refund gives the coupon use back; a partial refund keeps it.
- **Legacy behaviour:** a cancelled order gives its coupon use back. A refund gives it back only
  once the order's payment is fully refunded, whether by one full refund or by partial refunds
  that add up to the total. A partial refund that leaves money on the order keeps the use. Giving
  the use back lowers the coupon's use count, so a one-time or capped coupon can be used again.
- **Evidence:** `services/order.service.ts` (`releaseCoupon` on cancel),
  `services/outboxHandlers.ts` (`refund_benefits`), `services/coupon.service.ts`
  (`releaseForOrder`)
- **Question:** does a full refund give the coupon use back, and what does a partial refund do?
  Moved here from the legacy review.
- **Story:** KAN-103, KAN-116
- **Recommendation (2026-12-18):** Keep: a cancel or a full refund gives the coupon use back; a partial refund keeps it, because the customer still has a paid order that used the coupon. Legacy: cancel at `services/order.service.ts:882` and `:985-987`, full refund only at `services/outboxHandlers.ts:39-40`, release at `services/coupon.service.ts:465`.

### BR-015: Loyalty points after a partial refund

- **Kind:** question
- **Status:** deferred (2026-12-19): on hold until loyalty (KAN-12) is reintroduced.
- **Status:** approved (2026-12-21): any refund, partial or full, takes back all the points the
  order earned; spent points that cannot be taken back become points owed. Replaced on 2027-01-02.
- **Status:** approved (2027-01-02): a partial refund takes back the matching share of the points;
  a full refund, a cancel or an abandonment takes back all of them.
- **Question:** how does a partial refund take back loyalty points? Moved here from the legacy
  review.
- **Story:** KAN-124 (deferred with the loyalty epic KAN-12); answered when loyalty is picked up
- **Recommendation (2026-12-18):** Defer: no recommendation until the loyalty epic (KAN-12) is picked up. Legacy takes points back for partial refunds in `services/loyalty.service.ts:873-888`, which is the starting point then.
- **Decision (2026-12-21):** the product owner chose to take back everything, to stop partial
  refunds being used to keep points after getting money back. Any refund of an order, partial or
  full, and a cancel or abandonment, takes back all the points the order earned: its base points,
  campaign bonuses and the signup bonus if that order paid it. Points spent on the order (a reward
  or pay with points) are given back on a cancel, an abandonment or a full refund, never on a
  partial refund. When the take-back is bigger than the balance because the member already spent
  the points, the balance goes to zero, the reversal row records what was taken, and the rest is
  recorded as points owed; the member's next earnings pay the points owed back first, and the
  balance never goes below zero. A refund before the order earned means it never earns. Built in
  KAN-124 (`LoyaltyOrders.refund`, ADR 0018); tests in `LoyaltyOrdersIT`.
- **Decision (2027-01-02):** the product owner chose the matching share for a partial refund, as
  Square does. The share is what was refunded of the order's total so far, so several refunds
  together never take more than one refund of the same money. Each row of the ledger gives back its
  share rounded down. An order that is partly refunded before it earned earns the rest. A dispute
  that the restaurant lost counts as refunded money in the order and its reports, and takes points
  the same way; the points and the coupon the guest used on that order stay used. Everything else
  from 2026-12-21 stays: points owed, and spent points given back only on a cancel, an abandonment
  or a full refund.

### BR-016: Sign-in when the bot check provider is down

- **Kind:** question
- **Status:** answered (2026-12-19): refuse sign-in while Turnstile cannot reach Cloudflare.
- **Legacy behaviour:** when Google cannot be reached, reCAPTCHA lets the sign-in through ("allows
  sign-in when Google can't be reached"). When Cloudflare cannot be reached, Turnstile refuses it
  ("fails closed when Siteverify is unavailable"). The two providers do opposite things.
- **Evidence:** `services/recaptcha.service.ts`, `services/turnstile.service.ts`
- **Question:** when the bot check provider is down, should sign-in be allowed (customers can
  still sign in, but bots are not checked) or refused (safer, but nobody can sign in at that
  location until the provider is back)? Lockout and rate limits apply either way. Since the re-plan
  only Turnstile is built, so the reCAPTCHA behaviour goes away; until this is answered KAN-59
  keeps Turnstile's refusal.
- **Story:** KAN-59
- **Recommendation (2026-12-18):** Keep: Turnstile's refusal when Cloudflare cannot be reached (`services/turnstile.service.ts:72-73`). Only Turnstile is built since the re-plan, so reCAPTCHA's opposite behaviour (`services/recaptcha.service.ts:76-77`) goes away with it, and lockout and rate limits still apply.

### BR-017: Tax is charged on the subtotal before the coupon

- **Kind:** question
- **Status:** answered (2026-12-19): tax what is left after the store's own coupon.
- **Legacy behaviour:** tax is the subtotal times the tax rate, before any coupon comes off. A
  100.00 order with a 20.00 coupon at 8 percent pays 8.00 tax, not 6.40 (the legacy test "applies
  points after the coupon" adds 8 tax to a 100 order with a 20 coupon). In many US states a
  store's own coupon lowers the taxable amount.
- **Evidence:** `services/OrderCalculationService.ts`
- **Question:** keep tax on the subtotal before the coupon, or tax what is left after the coupon?
  Until this is answered, no scenario combines a coupon with tax.
- **Story:** KAN-93, KAN-100; scenarios in KAN-191
- **Recommendation (2026-12-18):** Fix: tax what is left after the store's own coupon, which is how most US states treat a retailer's coupon. Legacy already works out the after-coupon amount (`services/OrderCalculationService.ts:133`) but taxes the full subtotal (`:152-153`). The 100.00 order with a 20.00 coupon at 8 percent then pays 6.40 tax. Worth confirming for the states the brands sell in.

### BR-018: Prices never include tax

- **Kind:** question
- **Status:** answered (2026-12-19): prices stay before tax, with no tax-inclusive setting.
- **Legacy behaviour:** menu prices are always before tax, and tax is added on top at checkout.
  There is no setting for prices that already include tax.
- **Evidence:** `services/OrderCalculationService.ts`
- **Question:** does any brand need prices that include tax? If not, the new backend keeps tax
  added on top and the tax scenarios cover only that.
- **Story:** KAN-93; scenarios in KAN-191
- **Recommendation (2026-12-18):** Keep: prices before tax, tax added at checkout, no tax-inclusive setting. That is how US menus are priced (`services/OrderCalculationService.ts:152-156`), and no brand needs anything else today; a setting would be built only when one does.

### BR-019: Tips with fractions of a cent

- **Kind:** question
- **Status:** answered (2026-12-19): refuse a tip with more than two decimals.
- **Legacy behaviour:** the order form accepts any tip of zero or more, including one such as
  5.555. The total is added up with the tip as sent, and both are rounded only when saved.
- **Evidence:** `validators/order.validator.ts`, `services/order.service.ts`
- **Question:** refuse a tip with more than two decimals, or round it?
  The tip scenarios hold only whole-cent tips until this is answered.
- **Story:** KAN-93, KAN-95; scenarios in KAN-191
- **Recommendation (2026-12-18):** Fix: refuse a tip with more than two decimals with `400`, like any other malformed amount. Legacy accepts any non-negative number (`validators/order.validator.ts:76-79`).

### BR-020: Late hours after midnight are judged by the next day's hours

- **Kind:** fix
- **Status:** approved (2026-12-19)
- **Legacy behaviour:** "open now" looks only at the hours of the current day in the location's
  time zone. When a day's hours run past midnight, the hours after midnight are judged by the
  next day's row instead. A location open Friday 18:00 to 02:00 and closed on Saturday shows as
  closed at 01:00 on Saturday morning. A location closed on Sunday and open Monday 18:00 to 02:00
  shows as open at 01:00 on Monday morning.
- **Evidence:** `services/locationHours.service.ts` (`isOpenAt`, `isWithinOpenWindow`)
- **New behaviour:** the hours after midnight belong to the day the hours started on.
- **Held scenarios:** the two examples above. The legacy results are closed and open; the fix
  gives open and closed.
- **Story:** KAN-75; scenarios in KAN-192
- **Recommendation (2026-12-18):** Fix: hours after midnight belong to the day they started on, as the entry says. Legacy looks only at today's row (`services/locationHours.service.ts:221-231`).

### BR-021: Closing at midnight with a last order time opens nearly all day

- **Kind:** fix
- **Status:** approved (2026-12-19)
- **Legacy behaviour:** a close time of 00:00 is read as the start of the day. With the default
  30 minute buffer, the last order time becomes 23:30 and the hours are treated as running past
  midnight, so a location open 11:00 to 00:00 shows as open at 05:00.
- **Evidence:** `services/locationHours.service.ts` (`isWithinOpenWindow`)
- **New behaviour:** a close time of 00:00 means the end of that day, so the location takes
  orders from 11:00 until 23:30.
- **Held scenarios:** 11:00 to 00:00 checked at 05:00 (legacy open, fix closed) and at 23:45
  (legacy open, fix closed).
- **Story:** KAN-75; scenarios in KAN-192
- **Recommendation (2026-12-18):** Fix: a close time of 00:00 means the end of that day, as the entry says. Legacy reads it as minute 0 and treats the hours as running past midnight (`services/locationHours.service.ts:313-325`).

### BR-022: Closed for today follows the server's date

- **Kind:** fix
- **Status:** approved (2026-12-19)
- **Legacy behaviour:** "closed for today" and "not accepting orders" apply only when the time
  checked falls on today's date as the server's own clock sees it, not the location's. Near
  midnight, when the server and the location are on different dates, a location marked closed
  for today can show as open, and next opening times can skip or repeat a day.
- **Evidence:** `services/locationHours.service.ts` (`isOpenAt` uses `toDateString`)
- **New behaviour:** "today" is the location's date in its own time zone.
- **Held scenarios:** none yet. The rows in `business-hours/open-now.csv` run with the clock at
  the time checked, so they hold whichever way the server's time zone is set.
- **Story:** KAN-75; scenarios in KAN-192
- **Recommendation (2026-12-18):** Fix: today is the location's date in its own zone, as the entry says. Legacy compares against the server's date (`services/locationHours.service.ts:182-183` and `:213-215`).

### BR-023: Staff can move an unpaid online order forward

- **Kind:** question
- **Status:** answered (2026-12-19): yes. An online order whose payment is not paid can only wait or be cancelled.
- **Legacy behaviour:** the status rules look only at the order's status and fulfillment type.
  An online order whose payment is still pending or failed can be confirmed, prepared and
  delivered by staff like a paid one.
- **Evidence:** `services/order.service.ts` (`validateStatusTransition`, `updateOrderStatus`)
- **Question:** should an online order wait for its payment before staff can confirm it?
  The order state scenarios hold only the status rules until this is answered.
- **Story:** KAN-98, KAN-112; scenarios in KAN-192
- **Recommendation (2026-12-18):** Fix: answer the question with yes: an online order whose payment is not paid can only wait or be cancelled. Legacy starts it as pending (`services/order.service.ts:167-173`), and pending allows confirm, prepare, ready and out for delivery (`services/order.service.ts:1670-1677`).

### BR-024: A zero-discount coupon spends a limited use

- **Kind:** fix
- **Status:** approved (2026-12-23, KAN-264). The product owner approved it, following Toast and
  Square, which hold a discount back until its conditions are met.
- **Legacy behaviour:** a coupon whose computed discount is $0 is accepted and its use is
  consumed: a spend-x-get-y coupon below its spend, or a free-item coupon whose item is not in
  the cart, burns one of a limited number of uses for nothing.
- **Evidence:** `services/coupon.service.ts` `calculateDiscount`, pinned by
  `coupon-discount-16` and `coupon-discount-21` in `coupons/discounts.csv`.
- **New behaviour:** the coupon is refused with `COUPON_NO_DISCOUNT` (422) and no use is
  consumed, at quote/check time and again when a use would be reserved. The discount
  calculation itself is unchanged; only accepting a $0 result changes.
- **Story:** KAN-264
- **Recommendation (2026-12-22):** Fix: refuse the coupon with a clear problem code so the
  customer can add items or drop the code, instead of silently spending the use.
