# Go-live security review, December 25, 2026

The manual review that the [go-live checklist](../go-live-checklist.md) asks for (KAN-167). It
covers `main` at `013ac04` and was done by a reviewer who wrote none of the code under review.

This repository is public, so a finding that was not fixed when the review was written is described
only in general terms here. Its Jira card holds the details.

## Result

- No way was found for one restaurant to reach another restaurant's data, for one customer to
  reach another customer's, or for input to become part of a query.
- Three High findings, all fixed with this review.
- Two smaller gaps in the rate limits, fixed with this review as well.
- Other Medium and Low findings, each held by its own card and listed at the end.

## What was checked, and how

The review read the code and followed each route from its handler to the database. It ran no
scans and sent no traffic to staging. Fixes were tested against a local copy.

| Area | How it was checked | Outcome |
|---|---|---|
| Authorization on every route | The rule of all 327 handlers was listed and compared with `AuthorizationMatrixIT` and the location checks in the services behind it | Two findings: H3, and KAN-276 |
| Tenant isolation | All 87 tables: 75 carry `tenant_id`, and the 12 without it hold platform data only (tenants, plans, operators and their sign-in records, platform fees and activity log, location categories, unrouted Stripe events, scheduled tasks). Every query that reads across tenants was read: they are cleanup jobs, operator lists, the Stripe account lookup and printer status | No finding |
| Queries built from text | Every raw query was read. The parts that are spliced in are fixed fragments and allow-listed column names, and every value is bound | No finding |
| Orders, coupons, fees and pricing | Prices, fees and discounts come from the server; the review tried to change them through quantities, modifiers, tips, coupons, points and the order of steps | H1, H2, and cards below |
| Payments and refunds | Stripe signatures, replay, account to restaurant matching, amounts, refunds above the amount paid, disputes | Signatures, matching and refund ceilings held. Cards below |
| Loyalty | Earning, spending, adjustments, limits and reversals | Cards below |
| Reservations, catering, scheduled orders, contact forms | Limits, private links, bot checks, what the emails say | KAN-329 |
| Sign-in, sessions, operator console | Passwords, tokens per audience, refresh rotation, second factor, invitations, fresh-code rules | Held |
| Uploads | Signed address, type, size and content checks, storage folder per restaurant | Held; KAN-332 |
| Secrets | Stripe, Google Maps, Turnstile, mail and storage keys: where they are read, stored, logged and sent | Held |
| Emails and exports | HTML escaping, spreadsheet formulas in CSV files | Held |
| Build workflows | Which events can reach secrets, and with whose code | Held |

DoorDash is not built yet, so there was nothing of it to review. Printing is paused; its open
points are in KAN-285 and KAN-293.

## High findings, fixed

| # | Finding | Where (at `013ac04`) | Fix | Proof |
|---|---|---|---|---|
| H1 | An amount written with an exponent stands for a number too large to calculate with, so one public quote request could keep a processor core busy for a long time | `shared/json/StringDecimalDeserializer.java:31`, `order/api/PlaceOrderRequest.java:56` | Every decimal in a request is written in full, with at most 40 characters, and a tip has a size limit | `JsonConventionsTest.read_decimalWithAnExponentOrTooLong_isRejectedBeforeAnyArithmetic`, `CheckoutE2eIT.tipTooLargeOrWithAnExponent_isRefusedBeforePricing` |
| H2 | Only the delivery check had a daily budget for Google address lookups. Checking a cart and asking for a quote, which are public too, had none, so a script could run up the Google bill | `cart/application/CartValidator.java:250`, `location/application/Geocoder.java:100` | Every lookup a request causes counts towards a daily budget for that visitor, on every route (100 new addresses, `GOOGLE_MAPS_DAILY_CLIENT_BUDGET`). It also stops one visitor from spending a restaurant's delivery-check budget | `DeliveryZoneIT.cartChecksAndQuotes_pastOneVisitorsDailyLookups_areRefused_whileOtherVisitorsGoOn`, `GeocodeBudgetTest`, `GeocoderTest` |
| H3 | Cancelling a paid order refunds it in full, and any staff account could do it, although staff may not refund | `order/application/OrderStatuses.java:80` | Only a manager or an owner cancels an order that holds a card payment. Staff still cancel cash and unpaid orders | `CancelledOrderPaymentE2eIT.cancellingPaidOrder_takesManager_whileStaffStillCancelCashOrders`, `StaffMemberTest` |

## Smaller findings, fixed

| Severity | Finding | Where (at `013ac04`) | Proof of the fix |
|---|---|---|---|
| Medium | Limits per address counted every IPv6 address by itself, while one connection usually has a whole network of them. They now count the network | `shared/security/RateLimitFilter.java`, `FailedAuthenticationRateLimitFilter.java`, `TurnstileInterceptor.java` | `ClientAddressTest`, `RateLimitFilterTest.oneIpv6Network_sharesOneBucket` |
| Low | An API path with an escaped letter was served but not counted by the overall limits | `shared/security/RateLimitFilter.java:110`, `FailedAuthenticationRateLimitFilter.java:53` | `RateLimitFilterTest` |

## Findings on their own cards

They were fixed later on December 25, 2026. One part of KAN-276 is left, who may add managers, and
KAN-336 changes it.

| Severity | Subject | Card |
|---|---|---|
| Medium | Payment webhook robustness | KAN-278 |
| Medium | Delivery pricing | KAN-328 |
| Medium | Limits on automated guest use | KAN-329 |
| Medium | Credit card surcharge, only when it is turned on (off by default) | KAN-330 |
| Medium | Loyalty points after a lost dispute or a late refund | KAN-331 |
| Medium | Picture checks | KAN-332 |
| Medium | Coupon uses after a cancel | KAN-333 |
| Medium | Payments and refunds whose webhook never arrives | KAN-334 |
| Medium | What managers see and approve beyond their own locations | KAN-276, KAN-336 |
| Low | Coupon eligibility edges | KAN-280 |
| Low | Public menu edges | KAN-281 |
| Low | Production settings that only warn when they are missing | KAN-275 |
