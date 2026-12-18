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
  legacy behaviour is kept) or `answered` for a question, with the date.
- **Evidence.** The legacy file that shows the behaviour, at legacy commit
  `4a4a7a74db85da8fa7b82e856b8327274ad956bb`. Test titles are quoted where a test asserts it.
- **Story.** The story that builds the new behaviour and adds the test that pins it.

An entry is never deleted. When a decision changes, the entry gets a new status line.

## Entries

### BR-001: Location list ignores the city and state filters

- **Kind:** fix
- **Status:** proposed
- **Legacy behaviour:** `GET /v1/locations?city=…&state=…` returns every location. The legacy
  tests say so in their titles, "should return all locations when city filter is provided
  (filtering not implemented)", and the admin test "should filter locations by city" only checks
  that the result is a list.
- **Evidence:** `integration/location.integration.test.ts`, `integration/admin.integration.test.ts`
- **New behaviour:** the filters narrow the list, or the endpoint does not accept them. A filter
  the API accepts must work.
- **Story:** KAN-74

### BR-002: Menu reads for an unknown location return an empty menu

- **Kind:** fix
- **Status:** proposed
- **Legacy behaviour:** the public menu and category reads answer `200` with an empty list for a
  location that does not exist ("should return empty array for non-existent location"). The
  location endpoints answer `404` for the same id.
- **Evidence:** `integration/menu.integration.test.ts`
- **New behaviour:** `404` problem details for an unknown or inactive location, the same as the
  location endpoints. An existing location with no items still returns an empty list.
- **Story:** KAN-86

### BR-003: Password rules

- **Kind:** fix
- **Status:** proposed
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

### BR-004: An invalid token lifetime setting silently becomes 15 minutes

- **Kind:** fix
- **Status:** proposed
- **Legacy behaviour:** when the access token lifetime setting cannot be parsed, the token
  helper quietly uses 15 minutes.
- **Evidence:** `utils/jwt.util.ts`
- **New behaviour:** an invalid lifetime stops the application at startup with a message naming
  the setting, like every other invalid setting (KAN-46).
- **Story:** KAN-55

### BR-005: Sign-up accepts a role field and ignores it

- **Kind:** fix
- **Status:** proposed
- **Legacy behaviour:** the sign-up validator accepts a `role` field, and the service then always
  creates a customer. A client sending `role` gets no error and a different result from the one
  it asked for.
- **Evidence:** `validators/auth.validator.ts`, `services/auth.service.ts`
- **New behaviour:** sign-up has no role field; an unknown field is refused with `400`, which
  is the general JSON rule from KAN-37.
- **Story:** KAN-58

### BR-006: Any manager or admin can create a payment for any order in the brand

- **Kind:** fix
- **Status:** proposed
- **Legacy behaviour:** creating a payment intent checks only that a staff caller is a manager or
  admin of the brand, not that a manager runs the order's location. The intent is then created
  with the staff member as the payer, so the staff member's saved Stripe customer is attached to
  the customer's order.
- **Evidence:** `services/payment.service.ts`
- **New behaviour:** a customer pays for their own orders. Staff may take a payment only for an
  order at a location they manage (admins: any location in the brand), and the payer is the
  order's customer or a guest, never the staff member.
- **Story:** KAN-111; authorization cases in KAN-119. Saved payment methods follow it in KAN-113 (deferred)

### BR-007: Managers can read and cancel orders at locations they do not manage

- **Kind:** fix
- **Status:** proposed
- **Legacy behaviour:** the order endpoints pass a user id only for customers, so a manager can
  read, and cancel, any order in the brand. The live order feed already limits managers to their
  own locations ("gives managers only locations they manage"), so the two disagree.
- **Evidence:** `controllers/order.controller.ts`, `services/order.service.ts`
- **New behaviour:** managers see and change orders only at locations they manage, in every
  endpoint and in the live feed. Admins see the whole brand.
- **Story:** KAN-97, KAN-98; authorization matrix in KAN-68 and KAN-109. The live feed follows it in KAN-107 (deferred)

### BR-008: A missing time zone means America/New_York

- **Kind:** fix
- **Status:** proposed
- **Legacy behaviour:** when a location has no time zone, hours, order times and "open now" are
  worked out in America/New_York.
- **Evidence:** `services/location.service.ts`, `services/locationHours.service.ts`,
  `services/order.service.ts`
- **New behaviour:** a location's time zone is required and stored as an IANA zone id. There is
  no default zone anywhere in the code.
- **Story:** KAN-73, KAN-75

### BR-009: A location with no hours is open all the time

- **Kind:** question
- **Status:** proposed
- **Legacy behaviour:** when no opening hours are set for a location, it counts as open 24 hours
  a day, every day, and takes orders.
- **Evidence:** `services/locationHours.service.ts`
- **Question:** should a location with no hours be open all the time, or closed until hours are
  set? Closed is the safer default for a new location.
- **Story:** KAN-75

### BR-010: Menu categories with no location

- **Kind:** question
- **Status:** proposed
- **Legacy behaviour:** a category may have no location, and then it shows on the menu of every
  location in the brand.
- **Evidence:** `repositories/CategoryRepository.ts`
- **Question:** keep brand-wide categories, or make every category belong to one location?
- **Story:** KAN-85

### BR-011: Percentage coupons round down to the cent

- **Kind:** question
- **Status:** proposed
- **Legacy behaviour:** a percentage discount is rounded down to the cent ("rounds percentage
  discounts down to the cent"), so the customer never gets the extra half cent.
- **Evidence:** `services/coupon.service.ts`
- **Question:** keep rounding down, or round half up? Tax rounding is still open (BR-013). The
  golden pricing scenarios pin whichever is chosen.
- **Held scenario:** 15 percent off 23.99 gives 3.59 in legacy (3.5985 rounded down); round half
  up would give 3.60. The coupon scenarios keep this row out until this is answered.
- **Story:** KAN-100; scenarios in KAN-191

### BR-012: Free text is stripped of HTML on input

- **Kind:** change
- **Status:** proposed
- **Legacy behaviour:** order free text (special instructions, drop-off and driver notes, and a
  guest's name and phone) has anything between `<` and `>` removed before it is saved, so an
  instruction such as `<no onions>` is saved as an empty string.
- **Evidence:** `utils/sanitize.util.ts`, used by `services/order.service.ts`
- **New behaviour:** text is saved as the user typed it, and is escaped where it is shown: in
  email templates, receipts and the UI. Null bytes and control characters are still refused at
  validation. This keeps what customers typed and protects every output rather than one input.
- **Story:** KAN-40, KAN-61, KAN-135

### BR-013: Tax rounding mode

- **Kind:** question
- **Status:** proposed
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

### BR-014: Coupon use after a refund

- **Kind:** question
- **Status:** proposed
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

### BR-015: Loyalty points after a partial refund

- **Kind:** question
- **Status:** proposed
- **Question:** how does a partial refund take back loyalty points? Moved here from the legacy
  review.
- **Story:** KAN-124 (deferred with the loyalty epic KAN-12); answered when loyalty is picked up

### BR-016: Sign-in when the bot check provider is down

- **Kind:** question
- **Status:** proposed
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

### BR-017: Tax is charged on the subtotal before the coupon

- **Kind:** question
- **Status:** proposed
- **Legacy behaviour:** tax is the subtotal times the tax rate, before any coupon comes off. A
  100.00 order with a 20.00 coupon at 8 percent pays 8.00 tax, not 6.40 (the legacy test "applies
  points after the coupon" adds 8 tax to a 100 order with a 20 coupon). In many US states a
  store's own coupon lowers the taxable amount.
- **Evidence:** `services/OrderCalculationService.ts`
- **Question:** keep tax on the subtotal before the coupon, or tax what is left after the coupon?
  Until this is answered, no scenario combines a coupon with tax.
- **Story:** KAN-93, KAN-100; scenarios in KAN-191

### BR-018: Prices never include tax

- **Kind:** question
- **Status:** proposed
- **Legacy behaviour:** menu prices are always before tax, and tax is added on top at checkout.
  There is no setting for prices that already include tax.
- **Evidence:** `services/OrderCalculationService.ts`
- **Question:** does any brand need prices that include tax? If not, the new backend keeps tax
  added on top and the tax scenarios cover only that.
- **Story:** KAN-93; scenarios in KAN-191

### BR-019: Tips with fractions of a cent

- **Kind:** question
- **Status:** proposed
- **Legacy behaviour:** the order form accepts any tip of zero or more, including one such as
  5.555. The total is added up with the tip as sent, and both are rounded only when saved.
- **Evidence:** `validators/order.validator.ts`, `services/order.service.ts`
- **Question:** refuse a tip with more than two decimals, or round it?
  The tip scenarios hold only whole-cent tips until this is answered.
- **Story:** KAN-93, KAN-95; scenarios in KAN-191

### BR-020: Late hours after midnight are judged by the next day's hours

- **Kind:** fix
- **Status:** proposed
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

### BR-021: Closing at midnight with a last order time opens nearly all day

- **Kind:** fix
- **Status:** proposed
- **Legacy behaviour:** a close time of 00:00 is read as the start of the day. With the default
  30 minute buffer, the last order time becomes 23:30 and the hours are treated as running past
  midnight, so a location open 11:00 to 00:00 shows as open at 05:00.
- **Evidence:** `services/locationHours.service.ts` (`isWithinOpenWindow`)
- **New behaviour:** a close time of 00:00 means the end of that day, so the location takes
  orders from 11:00 until 23:30.
- **Held scenarios:** 11:00 to 00:00 checked at 05:00 (legacy open, fix closed) and at 23:45
  (legacy open, fix closed).
- **Story:** KAN-75; scenarios in KAN-192

### BR-022: Closed for today follows the server's date

- **Kind:** fix
- **Status:** proposed
- **Legacy behaviour:** "closed for today" and "not accepting orders" apply only when the time
  checked falls on today's date as the server's own clock sees it, not the location's. Near
  midnight, when the server and the location are on different dates, a location marked closed
  for today can show as open, and next opening times can skip or repeat a day.
- **Evidence:** `services/locationHours.service.ts` (`isOpenAt` uses `toDateString`)
- **New behaviour:** "today" is the location's date in its own time zone.
- **Held scenarios:** none yet. The rows in `business-hours/open-now.csv` run with the clock at
  the time checked, so they hold whichever way the server's time zone is set.
- **Story:** KAN-75; scenarios in KAN-192

### BR-023: Staff can move an unpaid online order forward

- **Kind:** question
- **Status:** proposed
- **Legacy behaviour:** the status rules look only at the order's status and fulfillment type.
  An online order whose payment is still pending or failed can be confirmed, prepared and
  delivered by staff like a paid one.
- **Evidence:** `services/order.service.ts` (`validateStatusTransition`, `updateOrderStatus`)
- **Question:** should an online order wait for its payment before staff can confirm it?
  The order state scenarios hold only the status rules until this is answered.
- **Story:** KAN-98, KAN-112; scenarios in KAN-192
