# Legacy test triage

The legacy backend has 106 test files. This page gives each one a verdict and the story whose
tests take over what it checked, so no business rule that a legacy test pins is lost, and no
legacy bug is copied into a new test. It follows the verification strategy in
[ADR 0010](../decisions/0010-verification-strategy.md) and [ADR 0015](../decisions/0015-golden-scenarios-without-capture.md). Paths are relative to the legacy test
folder, at legacy commit `4a4a7a74db85da8fa7b82e856b8327274ad956bb`.

## Verdicts

- **keep:** the behaviour is kept. The story writes its own test for it against the new API and
  code. Legacy test code is never copied, and cases the framework already guarantees (plain
  create, read, update and delete through Spring Data) are not repeated.
- **fix:** most of the file is kept, but some cases assert a legacy bug. The new test asserts
  the behaviour in the [business-rules decision log](business-rules-log.md) entry named in the
  reason, and is written only once the product owner has approved that entry.
- **drop:** nothing is carried over, because the code under test is not rebuilt or the test
  proves nothing. The reason says which.
- **deferred:** the rule is kept, but the story that builds it comes after go-live (the deferred
  features epic KAN-206, or the loyalty epic KAN-12). The row is checked when that story is
  picked up, not before go-live.

The verdicts follow the Dec 18 re-plan: stories it dropped are no longer named as owners, and
rows whose story it deferred are marked deferred.

A story named here owns the new tests for its row. Each phase's test story (KAN-68, KAN-84,
KAN-91, KAN-109, KAN-119, KAN-142, KAN-153 and KAN-165, and KAN-133 once loyalty is picked up)
checks before it closes that every row for its phase is covered.

## Findings about the legacy tests themselves

- **Rate limits are never tested.** Every limiter skips itself when the code runs under test, and
  the limiter tests mock the rate-limit library, so they pass whatever the limits are. KAN-65 tests
  real limits against PostgreSQL.
- **Loose assertions.** Some tests accept either of two outcomes, for example `200` or `404` for
  updating, deleting or changing the availability of a menu item that does not exist. The
  service does return `404`; the new tests assert the one correct status.
- **Tests that name a missing feature.** Three location tests are titled "(filtering not
  implemented)" and pass because filtering does nothing (BR-001).
- **Empty files.** Two files contain no tests.

## Phase 1: skeleton (KAN-6)

| Legacy test file | Verdict | Story | Reason |
| --- | --- | --- | --- |
| `unit/middleware/cors.test.ts` | keep | KAN-44 | Allow-listed origins only, credentials and preflight rules |
| `unit/middleware/errorHandler.middleware.test.ts` | keep | KAN-39, KAN-40 | The error format changes to problem details; kept: unexpected errors are masked, submitted values never appear in errors, a unique-constraint clash is `409`, a closed store has its own error code |
| `unit/middleware/validation.middleware.test.ts` | keep | KAN-40 | Every failing field reported with its message; a submitted password never appears in the response or the logs |
| `unit/middleware/health.test.ts` | keep | KAN-41 | Unhealthy (`503`) when the database is down; covered by KAN-41's tests |
| `unit/services/readiness.service.test.ts` | keep | KAN-41 | Readiness probes are not repeated on every call; covered by KAN-41's tests |
| `unit/middleware/root.test.ts` | drop | KAN-39 | No HTML page at `/`; an unknown route is a `404` problem details |
| `unit/utils/validateProduction.test.ts` | keep | KAN-46 | Missing or invalid keys stop startup, including base64 that is not canonical |
| `unit/utils/errors.util.test.ts` | drop | KAN-39 | Tests the legacy error classes, which are replaced by problem details |
| `unit/utils/response.util.test.ts` | drop | KAN-37, KAN-38 | Tests the legacy success envelope, which the new API does not use |
| `unit/swaggerPaths.test.ts` | drop | KAN-31 | Contains no tests; the OpenAPI contract is checked by KAN-31 |

## Phase 2: tenancy, authentication and rate limits (KAN-7)

| Legacy test file | Verdict | Story | Reason |
| --- | --- | --- | --- |
| `integration/tenantIsolation.integration.test.ts` | keep | KAN-54 | Two brands never see each other's data; same coupon code and order number allowed in each |
| `unit/repositories/tenantScope.test.ts` | keep | KAN-51, KAN-52 | Reads, sums, updates, deletes and raw reorders stay inside the brand; no brand means no query |
| `unit/middleware/tenant.middleware.test.ts` | fix | KAN-50 | Kept: tenant resolved from header or domain. Fixed: no fallback to the only active brand (legacy review) |
| `unit/utils/tenantContext.test.ts` | keep | KAN-50 | The tenant follows the request and is restored after a nested call |
| `unit/utils/tenantRunner.test.ts` | keep | KAN-53 | Jobs run once per active brand as that brand; one brand failing does not stop the rest |
| `unit/tenant.models.test.ts` | keep | KAN-49 | Domain host names are stored lowercased and trimmed |
| `integration/auth.integration.test.ts` | fix | KAN-58, KAN-60, KAN-62 | Sign-up, sign-in, refresh, logout and reset flows kept; password cases follow BR-003, the role field BR-005 |
| `unit/services/auth.service.test.ts` | fix | KAN-58, KAN-60, KAN-62 | As above, BR-003 and BR-005 |
| `unit/validators/auth.validator.test.ts` | fix | KAN-58, KAN-62 | Email and field rules kept; password composition rules follow BR-003; role field BR-005 |
| `unit/utils/password.util.test.ts` | fix | KAN-56 | Hash and verify kept; empty password and length limits follow BR-003 |
| `unit/utils/jwt.util.test.ts` | fix | KAN-55 | Secret length checks and token claims kept; the silent 15-minute fallback follows BR-004 |
| `unit/middleware/auth.middleware.test.ts` | keep | KAN-55, KAN-64 | A token works only for its own brand and an active user. The pre-tenancy token case is dropped: there are no old tokens in a fresh start (ADR 0009) |
| `unit/repositories/RefreshTokenRepository.test.ts` | keep | KAN-60 | Found only by hash and only before expiry; expired tokens cleaned up; all of a user's tokens removed together |
| `unit/repositories/PasswordResetTokenRepository.test.ts` | keep | KAN-62 | Found only by hash and only before expiry; all of a user's tokens removed together |
| `unit/repositories/UserRepository.test.ts` | keep | KAN-57 | Duplicate email refused; email lookup ignores case and stays in the brand; activation and search; plain CRUD cases not repeated |
| `integration/recaptchaLogin.integration.test.ts` | keep | KAN-59 | Kept for Turnstile: the bot check runs before the password, with the location's keys. The reCAPTCHA score cases are dropped, since only Turnstile is built |
| `unit/services/recaptcha.service.test.ts` | drop | KAN-59 | reCAPTCHA is not built; KAN-59 uses Turnstile only (BR-016) |
| `unit/services/turnstile.service.test.ts` | keep | KAN-59 | Checked with the location's secret and the caller's address; refused when Cloudflare cannot be reached; a replayed token refused |
| `unit/middleware/rateLimiter.middleware.test.ts` | drop | KAN-65, KAN-68 | Mocks the library and every limiter is skipped under test, so it proves nothing; KAN-65 tests real limits |
| `unit/utils/cache.test.ts` | keep | KAN-54 | Every cache key carries the brand; no key outside a brand. KAN-90 was dropped in the re-plan, so no story builds a shared cache; KAN-54's isolation tests cover any Spring Cache a story adds |
| `unit/services/emailSender.test.ts` | keep | KAN-61 | Per-location mail server with the platform server as fallback; no sender, no send |
| `unit/services/email.service.test.ts` | keep | KAN-61, KAN-105, KAN-106 | Templates and recipients for account and order emails |

## Phase 3: users, addresses and locations (KAN-8)

| Legacy test file | Verdict | Story | Reason |
| --- | --- | --- | --- |
| `integration/user.integration.test.ts` | keep | KAN-63, KAN-70 | Profile changes ignore fields like role; deactivation blocks sign-in; an email change signs the user out everywhere; admin management, with role checks. Account settings and data export wait for KAN-69 (deferred) |
| `unit/services/user.service.test.ts` | keep | KAN-63, KAN-70 | Profile updates with a unique email; deactivation removes refresh tokens; admin list and search |
| `integration/address.integration.test.ts` | keep | KAN-72 | A customer sees and changes only their own addresses; one default address |
| `unit/services/address.service.test.ts` | keep | KAN-72 | As above |
| `unit/repositories/UserAddressRepository.test.ts` | keep | KAN-72 | Default address switching; plain CRUD cases not repeated |
| `integration/location.integration.test.ts` | fix | KAN-74, KAN-76, KAN-81 | Location reads, management and radius search kept; the city and state filter cases follow BR-001. Manager assignment cases wait for KAN-77 (deferred) |
| `integration/admin.integration.test.ts` | fix | KAN-70, KAN-76 | Admin-only location management kept; "filter by city" follows BR-001. The dashboard cases are dropped with KAN-71 |
| `unit/services/location.service.test.ts` | fix | KAN-74, KAN-76 | Kept: slugs, open-now, settings. The default time zone follows BR-008 |
| `unit/services/locationHours.service.test.ts` | fix | KAN-75 | Overnight hours, holidays and closing early kept; a day with no hours is closed (BR-009); time zone BR-008 |
| `unit/repositories/LocationRepository.test.ts` | keep | KAN-73, KAN-74 | Filters, active locations, radius search, public fields by id or slug; plain CRUD cases not repeated |
| `unit/repositories/LocationHoursRepository.test.ts` | keep | KAN-73, KAN-75 | One row per day, closed days, time format checked |
| `unit/repositories/LocationManagerRepository.test.ts` | deferred | KAN-77 | No duplicate assignment; whether a manager has access to a location; a manager's locations |
| `unit/utils/reservedSlugs.test.ts` | keep | KAN-76 | A location slug cannot clash with a storefront page |
| `unit/utils/fulfillmentSettings.test.ts` | keep | KAN-76, KAN-95 | Pickup and delivery minimums are separate; zero is allowed |
| `unit/validators/restaurantSettings.validator.test.ts` | keep | KAN-76 | Ordering rules, policies, email opt-out, printer and receipt options |
| `integration/planStatus.integration.test.ts` | keep | KAN-162 | Admins only; shows which locations need attention; billing only warns. KAN-83 was dropped, and plan status is shown by KAN-162 |

## Phase 4: menu (KAN-9)

| Legacy test file | Verdict | Story | Reason |
| --- | --- | --- | --- |
| `integration/menu.integration.test.ts` | fix | KAN-86, KAN-87, KAN-88, KAN-89 | Menu reads, search, filters and management kept; unknown location follows BR-002; unknown item asserts `404` only |
| `unit/services/menu.service.test.ts` | fix | KAN-86, KAN-87, KAN-88 | As above, BR-002 |
| `unit/modifiers.test.ts` | keep | KAN-89, KAN-93 | Modifier groups and choices stay inside the brand; modifiers are priced into the order |
| `unit/repositories/CategoryRepository.test.ts` | keep | KAN-85, KAN-87 | Ordering and active categories; brand-wide categories kept (BR-010) |
| `unit/repositories/MenuItemRepository.test.ts` | keep | KAN-85, KAN-88 | Available items, search, reordering; the silent update of a missing item is not repeated |
| `unit/validators/menuItemOptionalFields.test.ts` | keep | KAN-88 | Optional fields may be left out or cleared; zero calories is a real value |

## Phase 5: orders, coupons, outbox and live events (KAN-10)

| Legacy test file | Verdict | Story | Reason |
| --- | --- | --- | --- |
| `integration/order.integration.test.ts` | fix | KAN-97, KAN-193 | Placing, listing and reading orders kept; manager scope follows BR-007 |
| `unit/services/order.service.test.ts` | fix | KAN-93 to KAN-98, KAN-193 | State transitions and cancel rules kept; manager scope BR-007, time zone BR-008; free text BR-012. Driver and prep-time update cases are dropped with KAN-99 |
| `unit/services/orderCalculation.service.test.ts` | deferred | KAN-124 | Points and rewards in the order total: applied after the coupon, earned on what is paid, none for guests. Loyalty comes after go-live; until then KAN-93 prices orders without points |
| `unit/validators/order.validator.test.ts` | keep | KAN-95 | Quantity 1 to 50, tip not negative, driver note up to 500 characters, ids well formed |
| `unit/controllers/order.controller.test.ts` | keep | KAN-97 | The customer comes from the session, never the body. The live feed cases wait for KAN-107 (deferred) |
| `unit/repositories/OrderRepository.test.ts` | keep | KAN-92, KAN-98 | Lookup by order number with related data; status and payment status updates |
| `unit/repositories/OrderItemRepository.test.ts` | keep | KAN-92 | Items and their modifier snapshots |
| `unit/services/coupon.service.test.ts` | keep | KAN-100, KAN-101, KAN-103 | Validity, minimums, limits per coupon and customer; rounding down to the cent kept (BR-011) |
| `unit/services/orderEmailSettings.test.ts` | keep | KAN-106 | A location can turn order emails off |
| `unit/services/paymentValidation.service.test.ts` | keep | KAN-95 | The payment method must be on at the location and fit the fulfillment type: cash on delivery only for delivery, cash on pickup only for pickup |
| `unit/utils/sanitize.util.test.ts` | fix | KAN-40 | Null-byte refusal is kept in validation. The HTML stripping cases are dropped (BR-012, approved) |

## Phase 6: Stripe payments and refunds (KAN-11)

| Legacy test file | Verdict | Story | Reason |
| --- | --- | --- | --- |
| `unit/services/payment.service.test.ts` | fix | KAN-111 | Online-only orders, one intent per order kept; staff payer and manager scope follow BR-006. Saved payment method cases wait for KAN-113 (deferred) |
| `unit/services/stripe.service.test.ts` | keep | KAN-111 | Redirect-based payments return to the brand's storefront |
| `unit/services/stripeAccounts.test.ts` | keep | KAN-110 | Saved keys used only after a passing connection test; an order reached through the account that took its payment. Orders paid to the environment account are dropped (fresh start) |
| `unit/controllers/stripe.controller.test.ts` | keep | KAN-114, KAN-115 | The same event twice changes the order once; a failure returns `500` so Stripe retries |
| `integration/stripePerLocation.integration.test.ts` | keep | KAN-110, KAN-111, KAN-114 | Each location takes payments and webhooks on its own Stripe account; a guest can pay for a guest order. The shared webhook cases are dropped |
| `integration/refunds.integration.test.ts` | keep | KAN-117, KAN-118 | Full, partial and item refunds never past the total; keyed replays; pending until the provider confirms; managers only at their own locations |
| `unit/services/refundCalculation.test.ts` | keep | KAN-116 | Refund amounts; source cases for the refund scenarios in KAN-192 |

## Phase 7: loyalty (KAN-12, deferred until after go-live)

| Legacy test file | Verdict | Story | Reason |
| --- | --- | --- | --- |
| `unit/services/loyaltyRules.test.ts` | deferred | KAN-121 | Tiers, campaigns, whole points rounded down, bonuses, reward prices and expiry dates; scenarios are written with loyalty |
| `unit/services/loyalty.service.test.ts` | deferred | KAN-121, KAN-123, KAN-124 | Earning on completion, redeeming, reversal on cancel and refund; partial refund waits on BR-015 |
| `unit/services/loyaltyQuote.service.test.ts` | deferred | KAN-122 | Quotes for guests and members; an invalid reward choice is reported, not thrown |
| `unit/services/loyaltyAdmin.service.test.ts` | deferred | KAN-126, KAN-127, KAN-128 | Member and redemption lists with filters, stats, and CSV exports that cannot run as spreadsheet formulas |
| `unit/services/loyaltyCatalog.service.test.ts` | deferred | KAN-129, KAN-130, KAN-131 | Rewards, tiers and campaigns with archive and restore |
| `unit/services/loyaltyJobs.service.test.ts` | deferred | KAN-132 | Reconciling orders, expiry, tier review and birthday credits, each once, carrying on after a failure |
| `unit/validators/loyalty.validator.test.ts` | deferred | KAN-122, KAN-127, KAN-131 | Quote input, adjustments need a non-zero amount and a reason, known reward fields only, campaign weekdays |
| `unit/repositories/LoyaltySettingsRepository.test.ts` | deferred | KAN-126 | One settings row per brand, with the program off until turned on |

## Phase 8: printing (KAN-13)

| Legacy test file | Verdict | Story | Reason |
| --- | --- | --- | --- |
| `unit/services/printing.test.ts` | keep | KAN-134 to KAN-137, KAN-142 | Byte layout of tickets and receipts; becomes the golden prints |
| `unit/services/printer.service.test.ts` | keep | KAN-141 | Sample, manual and automatic prints; refuses with no printer or printing off |
| `unit/services/printerSettings.service.test.ts` | keep | KAN-140 | Settings per location; printer ids not shared between brands; receipt defaults |
| `unit/services/mqttConnections.test.ts` | keep | KAN-138 | Saved broker credentials per location, reconnect after rotation; the environment fallback cases are dropped |
| `unit/services/mqttIntegration.test.ts` | keep | KAN-138, KAN-145 | Connection test without printing; credentials never shown |
| `unit/controllers/printerSettings.controller.test.ts` | drop | KAN-140 | Contains no tests |
| `unit/utils/mqttMigration.test.ts` | drop | none | One-off move of broker settings; nothing to move in a fresh start (ADR 0009) |
| `unit/utils/restaurantSettingsMigration.test.ts` | drop | none | One-off settings migration; nothing to migrate in a fresh start |

## Phase 9: DoorDash, reviews and integration settings (KAN-14)

| Legacy test file | Verdict | Story | Reason |
| --- | --- | --- | --- |
| `integration/integrations.integration.test.ts` | keep | KAN-145 | Admins only; save, test and remove a provider without ever returning a secret |
| `unit/services/integration.service.test.ts` | keep | KAN-145 | As above; the environment fallback cases are dropped (fresh start, ADR 0009) |
| `unit/services/integrationChecks.test.ts` | keep | KAN-145 | Connection tests that never put a secret in an error |
| `unit/utils/secretBox.test.ts` | keep | KAN-143 | Encrypt and decrypt round trip; tampering is detected |
| `integration/doordashPerLocation.integration.test.ts` | keep | KAN-149, KAN-151 | Each location's webhooks update only its own deliveries; the shared endpoint cases are dropped |
| `unit/services/doordash.service.test.ts` | keep | KAN-149, KAN-150 | Per-location client with timeouts (ADR 0014, no breaker); driver note and leave-at-door sent; rejected updates reported. Older deliveries on the environment account are dropped |
| `unit/controllers/doordash.controller.test.ts` | keep | KAN-151 | Per-location webhooks checked by the value agreed with DoorDash, which signs none; the legacy shared webhook cases are dropped |
| `integration/mapsPerLocation.integration.test.ts` | keep | KAN-147, KAN-148 | Each location uses its own Maps key, for that location's staff only |
| `unit/services/googleMaps.service.test.ts` | keep | KAN-147, KAN-148 | Geocoding and reviews; a key is never shown; Google down is a `502` |
| `integration/moveEnvKeys.integration.test.ts` | drop | none | Moves environment keys into locations; in a fresh start keys are entered per location (KAN-146 dropped) |

## Phase 10: platform administration (KAN-15)

| Legacy test file | Verdict | Story | Reason |
| --- | --- | --- | --- |
| `integration/platformAuth.integration.test.ts` | keep | KAN-155, KAN-164 | One-time setup link, then sign-in; platform and brand tokens kept apart; deactivated operators refused; sign-ins audited |
| `integration/platformTenants.integration.test.ts` | keep | KAN-156 to KAN-161 | Brands, members, domains, locations and integrations managed by operators |
| `unit/validators/platformLocation.validator.test.ts` | keep | KAN-159 | Hours, overnight ranges, fee and coordinate limits, closed delivery boundaries |

## Across phases

| Legacy test file | Verdict | Story | Reason |
| --- | --- | --- | --- |
| `integration/durableOperations.integration.test.ts` | keep | KAN-60, KAN-65, KAN-66, KAN-96, KAN-104, KAN-117, KAN-118 | Concurrency guarantees: one order per retried checkout, one job owner, refresh tokens used once, shared rate limits failing closed, side-effect tasks rolled back with their transaction (db-scheduler, ADR 0013), refunds without double spends. Each story writes the cases for its own area. Loyalty spending (KAN-124) and live events (KAN-107) wait for their deferred stories; go-live runs one instance, so the cross-instance fan-out case is dropped |

## Legacy test infrastructure

| Legacy test file | Verdict | Story | Reason |
| --- | --- | --- | --- |
| `setup/testDb.test.ts` | drop | none | Tests the legacy test database helper; Testcontainers replaces it |
| `db_import_check.test.ts` | drop | KAN-204 | A database connection check for the legacy import, which is parked |
| `unit/repositories/BaseRepository.test.ts` | drop | none | Tests the legacy generic repository; Spring Data provides this |
| `unit/utils/circuitBreaker.util.test.ts` | drop | none | Tests the hand-written breaker; outbound calls use Spring's built-in timeouts and retry instead (ADR 0014), with no breaker at go-live |
