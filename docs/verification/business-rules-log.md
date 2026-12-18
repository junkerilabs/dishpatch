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
- **Story:** KAN-93; scenarios in KAN-191

### BR-014: Coupon use after a refund

- **Kind:** question
- **Status:** proposed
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
