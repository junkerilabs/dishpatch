# Go-live security checklist

The focused checklist agreed in the Dec 18 re-plan (KAN-167). It covers authentication, sessions
and tokens, input validation, secrets, tenant isolation and authorization on every route. Each
item names the evidence that proves it: an automated test, a configuration check, a scan or a
review. The full ASVS 4.0.3 Level 2 requirement-to-evidence matrix comes after launch.

How to keep it current:

- Each phase's test story adds the items its phase touches and links the evidence.
- An item counts as met only when its evidence runs in CI or is a dated review.
- Before go-live every item is met, or recorded under "Accepted risks" with the owner's sign-off.
- The manual review at the end covers what tools can't check.

Status: **Met** (evidence in CI), **After launch** (a deferred story, accepted for launch only
once the owner signs it off below) or **Open** (still to do before go-live).

## Authentication

| Item | Evidence | Status |
|---|---|---|
| Passwords are 8 to 72 bytes, with no composition rules, and leaked passwords are refused (Have I Been Pwned, with a bundled list when it can't be reached) | `PasswordPolicyTest`, `CommonPasswordsTest`, `PasswordScenariosTest`, `SignInIT.register_shortPassword_isRefusedByThePolicy` | Met |
| Passwords are stored as Argon2id hashes, and an older bcrypt or weaker hash is upgraded at the next sign-in (KAN-189) | `PasswordConfigurationTest`, `SignInIT.login_bcryptHash_isReplacedWithArgon2idAndKeepsWorking` | Met |
| Sign-in, sign-up, password reset and email change give the same answer whether or not an account exists | `SignInIT.login_wrongPasswordAndUnknownEmail_getTheSameRefusal`, `SignInIT.register_takenEmail_answersTheSameAndKeepsTheFirstAccount`, `PasswordResetIT.forgot_unknownEmail_answersLikeKnownEmail_andSendsNothing`, `EmailChangeIT.request_forAnAddressWithAnAccount_answersTheSameAndSendsNothing`, `TakenEmailRaceIT`. Password reset answers about 7 ms later for a known address (it stores a link; median 9.3 ms against 2.3 ms on Dec 25); reaching that difference over the internet takes many tries, and each needs a fresh bot check and counts against five per 15 minutes per address (KAN-277) | Met |
| Five wrong passwords lock the account for a while, per tenant | `SignInIT.login_fiveWrongPasswords_locksTheAccountUntilTheLockRunsOut`, `SignInIT.login_wrongPasswords_leaveTheSameEmailInAnotherTenantAlone`, `FailedSignInsTest` | Met |
| Sign-in endpoints are rate limited and answer 429 with `Retry-After` | `RateLimitIT`, `RateLimitFilterTest`, `RateLimitE2eIT` | Met |
| Google address lookups can't be run up by strangers. Each visitor gets 100 lookups of new addresses a day over every route that looks one up: the delivery check, cart check, quote, checkout and staff pages (KAN-167). The public delivery check also validates the location first and is capped at 1,000 a day per restaurant and 10,000 for the platform (KAN-266). Over a cap it answers 429, and an address already looked up, or a point, still works | `GeocodeBudgetTest`, `GeocoderTest`, `DeliveryZoneIT.check_addressesPastTheDailyBudget_areRefused_whileCheckoutAndOtherRestaurantsGoOn`, `DeliveryZoneIT.cartChecksAndQuotes_pastOneVisitorsDailyLookups_areRefused_whileOtherVisitorsGoOn`, `DeliveryE2eIT` | Met |
| Sign-up and password reset always need a Turnstile bot check, and sign-in needs one after repeated failures from an address; an unreachable Cloudflare fails closed; a token made on another site or for another form is refused (KAN-275) | `TurnstileIT`, `TurnstileInterceptorTest`, `TurnstileE2eIT` | Met. Production needs its own `TURNSTILE_SECRET_KEY` at deploy time |
| Booking a table online needs a Turnstile check and is rate limited, simultaneous bookings never pass a location's guest limit, and a booking opens only by its private link, kept as a hash and dead 30 days after the visit | `TurnstileE2eIT.bookingTable_*`, `GuestReservationE2eIT`, `GuestReservationsTest` (KAN-303) | Met |
| An online booking counts toward a limit of 5 coming ones per email or phone at a location, an unpaid order gives a catering place or coupon use back after 30 minutes, and emails to a guest carry nothing the guest typed, since nobody has confirmed the address (KAN-329) | `GuestReservationE2eIT`, `AbandonedOrderE2eIT`, `OrderConfirmationE2eIT` | Met |
| Every customer and staff sign-in, and every operator sign-in, can ask for a Turnstile check (KAN-411) | `EverySignInCheckE2eIT`, `TurnstileE2eIT.signIn_*`, `TurnstileInterceptorTest` | Off until the pages send a token. Then set `TURNSTILE_EVERY_SIGN_IN=true` for the storefront and the restaurant admin, and `TURNSTILE_OPERATOR_SIGN_IN=true` for the operator console |
| Guest checkout can ask for a Turnstile check; signed-in customers never need one (KAN-329) | `TurnstileE2eIT.checkout_*`, `TurnstileInterceptorTest` | Off until the storefront sends a token, then set `TURNSTILE_GUEST_CHECKOUT=true` |
| Sending a catering inquiry needs a Turnstile check and is rate limited, and the confirmation leaves the sender's name and message out, so the form cannot send strangers a text of the sender's choosing | `TurnstileE2eIT.cateringInquiry_*`, `CateringInquiryE2eIT`, `CateringInquiryMailerTest` (KAN-300) | Met |
| Writing to a location needs a Turnstile check and is rate limited, the confirmation leaves the sender's name and message out, and messages are deleted after 90 days | `TurnstileE2eIT.contactMessage_*`, `ContactMessageE2eIT`, `ContactMessageMailerTest`, `ContactMessageRetentionIT` (KAN-314) | Met |
| Offers go only to an address that agreed to them, a stop works from the email without signing in and stands until the next yes, the link is kept as a hash, and only the confirmed owner of an address sees or changes its choice in an account (KAN-514) | `OfferConsentE2eIT`, `AutomaticEmailE2eIT`, `AuthorizationMatrixIT` | Met |
| A guest's own code works once, for the address it was sent to, and owners' coupon lists leave it out (KAN-515) | `AutomaticEmailE2eIT`, `PersonalCouponTest` | Met |
| Reset links are single-use and expire, a reset ends every session and is confirmed by email, and reset emails are limited per hour | `PasswordResetIT` | Met |
| Changing a password needs the current one and ends the user's other sessions | `PasswordResetIT.changePassword_*` | Met |
| A new email address is confirmed by a link, and the old address is told | `EmailChangeIT` | Met |
| Disabled accounts can't sign in or use a token they still hold | `SignInIT.login_disabledUser_isRefused`, `ProfileIT.disabledAccount_cannotReadItsProfile` | Met |
| A paired till or kitchen screen signs in as itself, reaches only what its kind lists at its own location, and stops at its next request once it is unpaired; its credential is stored as a hash (KAN-362) | `DeviceE2eIT`, `AuthorizationMatrixIT.pairedDevice_reachesOnlyWhatItsKindLists` | Met |
| A paired kitchen screen reads no guest's or customer's phone, email or address, moves an order only to preparing and ready, and holds its own limit of live streams (KAN-383) | `KitchenTicketsE2eIT.pairedKitchenScreen_*`, `LiveOrderE2eIT.sixKitchenScreens_*`, `AuthorizationMatrixIT.pairedDevice_reachesOnlyWhatItsKindLists` | Met |
| A code that pairs a device works once, for 15 minutes, in its own restaurant, only while whoever made it may pair devices, and is stored as a hash (KAN-386) | `DeviceE2eIT`, `EverySignInCheckE2eIT` | Met |
| A staff PIN works only on a paired till of a location the person works at and opens a short list there, whatever their role; five wrong ones lock PIN entry on that till until a manager unlocks it; PINs are stored as keyed hashes and never given out (KAN-363) | `StaffPinE2eIT`, `AuthorizationMatrixIT.personOnTill_reachesOnlyTheTillsList` | Met |
| Platform operators sign in with a second factor | `OperatorSignInIT`, `OperatorSignInE2eIT`, `AuthorizationMatrixIT` (KAN-199) | Met |
| Spending an operator second-step credential and starting the session are atomic, recovery codes can be regenerated with a fresh code, and operator lifecycle controls (password change/reset, disable, revoke sessions, unlock) are audited and never bypass the second factor | `OperatorSignInIT.recover_completionRefused_*`, `OperatorSignInIT.regenerateRecoveryCodes_*`, `OperatorSignInIT.lifecycle_*`, `OperatorSignInIT.changeOwnPassword_*`, `OperatorSignInE2eIT` (KAN-247, KAN-248) | Met |
| An operator password-step token belongs to one sign-in attempt, is spent once, expires in 2 minutes, and a full operator token cannot use the second-step endpoints; enrolment starts/restarts are audited, pending secrets expire and restarts are limited | `OperatorSignInIT.passwordStepToken_*`, `OperatorSignInIT.fullOperatorToken_*`, `OperatorSignInIT.enrolment_*`, `OperatorSignInE2eIT` (KAN-245, KAN-246) | Met |
| Only an administrator with a fresh authenticator code can invite an operator; the invitation link works once, a resent link ends the old one at once, a disabled operator's link is refused, and the invited operator chooses their own password and must set up an authenticator (KAN-321) | `OperatorInvitationIT`, `OperatorInvitationsTest`, `PlatformOperatorE2eIT` | Met |
| Restaurant owners and staff can turn on a second factor | KAN-182 | After launch |

## Sessions and tokens

| Item | Evidence | Status |
|---|---|---|
| Access tokens are short-lived (15 minutes), signed per audience (customer, staff, operator) with separate keys, and rotate without signing anyone out | `AccessTokenTest`, `AccessTokenKeysTest`, `AccessTokenPropertiesTest` | Met |
| Unsigned, tampered, expired, wrong-audience and other-algorithm tokens are refused | `AccessTokenTest.decode_*` | Met |
| Access tokens can be signed with a private key per audience, so another service verifies them with the published public key and holds no secret; tokens signed before the switch stay valid until they expire, and a public key never works as a secret (KAN-183) | `AccessTokenTest.decode_switchToPrivateKey_*`, `AccessTokenTest.decode_hmacMadeWithThePublicKey_isRejected`, `SigningKeyIT` | Met; off until `ACCESS_TOKEN_*_PRIVATE_KEYS` is set |
| Refresh tokens are random, kept only as SHA-256 hashes, sent in an `HttpOnly` cookie, bound to one tenant and rotated on every use | `OpaqueTokensTest`, `RefreshTokensTest`, `SignInIT.refresh_rotatesTheRefreshToken`, `SignInIT.refresh_fromAnotherTenant_isRefused` | Met |
| Reusing an old refresh token ends the whole session and is audited | `SignInIT.refresh_usedTokenAfterGrace_endsTheWholeSession`, `AuditLogIT.reusedRefreshToken_isRecorded` | Met |
| A password or role change makes existing refresh tokens useless | `SignInIT.refresh_afterPasswordChange_isRefused`, `SignInIT.refresh_afterRoleChange_isRefused` | Met |
| Demotion, disable and password change refuse already-issued access tokens at once, through the account token version named in each token | `SignInIT.accessToken_afterDemotion_isRefusedAtOnce`, `SignInIT.accessToken_afterDisable_isRefusedAtOnce`, `SignInIT.accessToken_afterPasswordChange_isRefusedAtOnce`, `PasswordE2eIT.change_oldAccessTokenIsRefusedAtOnce` (KAN-249) | Met |
| Sliding refresh sessions have an absolute family cap (customer 30 days, staff 7 days, an app on a person's phone 90 days, operator 12 hours) that active use cannot extend | `TokenFamiliesTest.rotate_activeUseCannotExtendTheFamilyPastItsAbsoluteCap`, `RefreshTokensTest.startSession_staffFamilyCapsAtSevenDaysAndCustomerAtThirty`, `OperatorRefreshTokensTest.startSession_familyCapsAtTwelveHours`, `SignInIT.refresh_familyPastItsAbsoluteCap_isRefused` (KAN-250) | Met |
| Logout ends the session and clears the cookie, and logout-all ends every session | `SignInIT.logout_endsTheSessionAndClearsTheCookie`, `SignInIT.logoutAll_endsEverySessionOfTheUser`, `AccountE2eIT` | Met |
| Owners and staff can add an authenticator app, an owner can require one, codes work once, wrong codes lock like wrong passwords, and recovery codes are hashed and audited (KAN-182) | `StaffAuthenticatorE2eIT`, `StaffAuthenticatorKeyRotationTest` | Met |
| A passkey works only for its own website, restaurant and challenge, and a copied one is refused (KAN-190) | `PasskeyE2eIT` | Met; off until `PASSKEY_ORIGINS` is set |
| A customer can download their data and delete their account; deletion removes personal data and keeps the accounts (KAN-69) | `AccountSettingsE2eIT` | Met |
| An app's sign-in puts no refresh token in a cookie and reads none, refuses browsers, shares the website's lockout and bot check, and its refresh token works only for apps (KAN-364) | `AppSignInE2eIT`, `TurnstileE2eIT.signIn_asksForTokenOnlyAfterRefusedSignIns`, `RefreshTokensTest.tokenOfOneKind_isUnknownToTheOther` | Met |
| An outside program gets in only by a person's approval, with a token the ordinary API refuses, and loses it when they or an owner take it back, their access changes or the restaurant turns programs off (KAN-372, [how](program-access.md)) | `ProgramAccessE2eIT`, `ProgramAccessIT` | Met; off until `PROGRAM_APPROVAL_PAGE` is set |
| A chat assistant reads only the restaurant its token names, only what the person who let it in may see, and changes nothing; no other token opens its address, and its own opens no other (KAN-396, [how](program-access.md#what-reads-the-token)) | `McpToolMatrixE2eIT`, `McpE2eIT`, `McpToolRulesTest`, `ToolMethodTest` | Met; off until `PROGRAM_APPROVAL_PAGE` is set |
| An owner can look up what a chat assistant asked for in whose name, without guests' details, and one that asks too fast is held back without slowing the person's own admin (KAN-399, [how](program-access.md#what-is-kept-of-each-call)) | `McpCallRecordE2eIT`, `ToolDeskTest`, `ProgramAccessIT` | Met; off until `PROGRAM_APPROVAL_PAGE` is set |
| Cookie-carrying requests need the CSRF token | `SignInIT.login_withoutCsrfToken_isForbidden`, `SignInIT.refresh_withoutCsrfToken_isForbidden`, `CsrfCookieIT`, `CsrfCookiesTest` | Met |
| The server keeps no session | `SecurityConfiguration` (stateless session policy) | Met |

## Input validation and errors

| Item | Evidence | Status |
|---|---|---|
| Unknown or misspelt JSON fields, trailing data and nulls for required numbers are refused, so a field like `role` can't be slipped into sign-up | `JsonConventionsTest.read_unknownProperty_isRejected`, `SignUpRoleScenariosTest` | Met |
| JSON bodies, headers and uploads have size limits, and deeply nested JSON is refused | `RequestSizeLimitsTest` | Met |
| An uploaded picture goes only into the restaurant's own folder, at the exact type and size signed; its real type and size are read from the file before it shows | `S3ImageStoreIT`, `ImageUploadsTest`, `PictureUploadE2eIT` | Met |
| Validation failures come back as problem documents that name the fields | `ValidationProblemsTest`, `GlobalExceptionHandlerTest` | Met |
| Lists are paged with a maximum page size, and sorting is limited to allowed fields | `PagingConventionsTest`, `SortAllowlistTest` | Met |
| Errors reveal no internals: unexpected errors return a generic 500 with the request id, and no response names the server or framework | `GlobalExceptionHandlerTest.unexpectedException_returnsGeneric500WithRequestIdOnly`, `HttpEdgeIT.responses_nameNoServerOrFramework`, `HttpEdgeIT.malformedRequest_errorPageNamesNoServerVersion` | Met |
| Every end-to-end response matches the published API contract | `ApiSession` (each `*E2eIT` checks against `docs/api/openapi.json`) | Met |
| A restaurant's own mail server can't be a private, reserved or test address, also when written as IPv6 that wraps an IPv4 address (KAN-283) | `SmtpSendersTest` | Met |
| Stripe webhooks are refused when the body is tampered with, the signature is missing or the delivery is a replay | `StripeWebhooksTest.refusesTamperedBodiesMissingSignaturesAndReplays`, `StripeWebhookE2eIT` | Met |
| Queries use bound parameters only, never text built from input. Raw SQL must go through the tenant-checked JDBC helper; the few queries that splice text (loyalty member and ledger filters, sort columns) splice only fixed fragments and allow-listed column names, with every value bound | `ArchitectureRules.rawSqlGoesThroughTenantJdbc`, `ArchitectureRules.nativeQueriesGoThroughTenantJdbc`; the [manual review](reviews/2026-12-25-go-live-review.md) read every one and none takes input | Met |
| Amounts in requests are plain decimals of bounded length, so none can be too large to calculate with (KAN-167) | `JsonConventionsTest.read_decimalWithAnExponentOrTooLong_isRejectedBeforeAnyArithmetic`, `CheckoutE2eIT.tipTooLargeOrWithAnExponent_isRefusedBeforePricing` | Met |

## Secrets

| Item | Evidence | Status |
|---|---|---|
| Under the `prod` profile a missing or weak setting stops startup: database logins, token keys, mail encryption key, CORS origins; in production also bot checks off or on test keys, a public address or metrics export without HTTPS, and a database connection without `sslmode=verify-full` (KAN-275) | `ProductionGuardrailsTest`, `DeploymentDatabaseSettingsTest`, `AccessTokenPropertiesTest`, `CorsPropertiesTest`, `ArchitectureRulesTest` (every settings class is validated) | Met |
| Secret values never reach logs or `toString` | `SensitiveDataMaskerTest`, the `toString` tests of each settings and token class | Met |
| Loyalty member emails: only owners see full addresses and export member, ledger and redemption CSVs; managers see masked addresses on every loyalty list and page (KAN-262). A manager can still search by email, which confirms an address exists, as Square and Toast allow staff with customer access | `MemberEmailsTest`, `LoyaltyLedgerListsIT`, `LoyaltyLedgerE2eIT` | Met |
| Customer list: managers see only who ordered at their locations, with masked email and phone; only owners see full details and export them, and each export is audited (KAN-318) | `CustomerE2eIT`, `MaskedContactTest` | Met |
| A tier that a live reward or campaign names as its minimum can't be archived or switched off, so the gate never opens for everyone (KAN-263) | `LoyaltyTiersIT`, `LoyaltyTierE2eIT` | Met |
| Restaurants' SMTP passwords are encrypted in the database | `TenantMailSettingsTest`, `TenantMailSettingsServiceTest` | Met |
| A stored SMTP password is never reused for a changed host, port, TLS mode or user name, and mail-settings changes are audited | `TenantMailSettingsServiceTest` (KAN-265; no endpoint yet) | Met |
| Stripe webhooks are stored without billing names, emails, addresses or card details, and finished events lose their payload after 90 days (KAN-260) | `StripePayloadRedactorTest` (also proves every handled event reads the same after redaction), `PaymentE2eIT.unknownPaymentWebhookForOwnOrder_isRetriedNotIgnored_andStoredWithoutPii`, `StripeEventRetentionTest` | Met |
| DoorDash webhooks, which DoorDash does not sign, are refused without the value the location agreed with it, compared in constant time; a genuine one only makes the server ask DoorDash itself (KAN-151) | `DoorDashWebhooksTest`, `DoorDashDeliveryE2eIT` | Met |
| No Stripe key is kept in the database: Stripe keys are the platform's own configuration and locations connect through Stripe Connect, so the per-location key table is gone (ADR 0019, KAN-232) | `V491__drop_location_integrations.sql`, `docs/decisions/0019-stripe-connect-direct-charges.md`, `DeploymentDatabaseSettingsTest` | Met |
| The secrets the database does keep (restaurants' SMTP passwords, locations' DoorDash keys, operator authenticator keys) are encrypted with Tink under a key id, old keys still decrypt, and a nightly task moves values to the newest key (KAN-143) | `SecretCipherTest`, `SecretsPropertiesTest`, `OperatorTotpKeyRotationTest`, `TenantMailSettingsServiceTest`, `MailPasswordKeyRotationTest` | Met |
| Secrets live only in environment variables and `deploy/.env`; the whole Git history is scanned for secrets in CI | `docs/operations/security-scanning.md`, required check "Scan history for secrets" | Met |
| The application's database login can't change the schema, the audit log or Flyway's history | `RuntimeLoginIT` (KAN-209) | Met |

## Tenant isolation

| Item | Evidence | Status |
|---|---|---|
| The tenant comes from the `X-Tenant` header or a registered domain, and suspended tenants are refused | `TenantFilterIT` | Met |
| A token works only for the tenant it was issued for | `TenantMatchIT`, `TenantMatchFilterTest`, `SignInIT.login_accountOfAnotherTenant_isRefused` | Met |
| Repositories stamp and filter by the bound tenant, refuse to save one tenant's row under another, and fail when no tenant is bound | `TenantIsolationIT`, `TenantRepositoryGuardTest`, `TenantJdbcIT` | Met |
| Another tenant's record answers 404, as if it didn't exist | `CrossTenantIT`, `TenancyE2eIT` | Met |
| Foreign keys between tenant tables carry `tenant_id`, so the database refuses cross-tenant references | `SchemaConventionsIT` | Met |
| Background jobs run bound to their tenant | `TenantTasksIT`, `TenantJobsTest` | Met |
| PostgreSQL row-level security as a further guard: a query that forgets its tenant still reads and writes only that tenant's rows ([how](row-level-security.md), KAN-181) | `RowLevelSecurityIT`, `SchemaConventionsIT` | Met |

## Authorization on every route

| Item | Evidence | Status |
|---|---|---|
| Every handler states who may call it, and the build fails when one doesn't | `HandlerAuthorizationIT`, `HandlerAuthorizationRulesTest` | Met |
| Every endpoint is checked for every caller: anonymous, customer, staff, manager, owner, platform operator | `AuthorizationMatrixIT.matrix_listsEveryEndpoint` (fails when an endpoint is missing from the matrix, so each phase adds its own) | Met for every endpoint on `main` on Dec 24; enforced for anything added later |
| Anything not opened is refused: unknown API paths, paths outside the API, handlers without a rule | `SecurityConfigurationTest` | Met |
| The matrix proves authorization, not just that an endpoint answered with an error. Method security runs after Spring validates the body, so a caller without the role can get 400 instead of 403 for an invalid body. Every endpoint that reads a body therefore has a sample body that passes validation. Callers who are let through must reach the handler with no validation or malformed-request error, and callers who aren't must get a security refusal with the right status: 401 without a token the route accepts (anonymous, or the other audience's token), 403 for a signed-in caller without the role. Path variables are filled with real-looking values (a date for date variables). | `AuthorizationMatrixIT.caller_isLetThroughOnlyWhenTheMatrixSaysSo`, `AuthorizationMatrixIT.matrix_givesEveryBodyEndpointSampleBody` (fails when an endpoint that reads a body has no sample) | Met for every endpoint on `main` on Dec 24; enforced for anything added later |
| Managers act on flagged payments only at their own locations; another location's or restaurant's flag answers 404 (KAN-257) | `PaymentE2eIT.flaggedPayments_areListedForStaff_andCanBeResolved`, `FlaggedPaymentsTest`, `AuthorizationMatrixIT` | Met |
| Managers see and change only people who work at their own locations, never customer accounts, read only their own locations' plan, and can't change a tax rate, the restaurant fee or legal text; an archived restaurant is read-only for operators (KAN-276) | `UserManagementIT.manager_*`, `LocationBillingIT.manager_seesOnlyTheirOwnLocations_andOwnersEveryOne`, `LocationManagementIT.update_ofTaxFeeOrLegalText_isForOwnersOnly`, `PlatformTenantIT.archivedTenant_isReadOnlyForOperatorsUntilReactivated`, `ManagerScopeE2eIT` | Met |
| Only an owner makes someone a manager or an owner, by invitation, role change or enabling a disabled account, so a manager can't add accounts with refund and loyalty limits of their own (KAN-336) | `AuthorizationMatrixIT.staffRole_isGivenOnlyByCallersWhoMay`, `UserManagementIT.manager_cannotMakeManager_byAnyRoute`, `UserManagementE2eIT` | Met |
| Operator tokens are accepted only on platform routes | `AuthorizationMatrixIT`, `AccessTokenTest.issueForTenant_operatorAudience_isRefused` | Met |
| The platform activity log is read only by operators and never by a restaurant owner; exporting it needs an administrator with a fresh authenticator code, and the export is itself recorded (KAN-163) | `ActivityLogIT.export_needsAdministratorWithFreshCode_whileEveryOperatorReads`, `ActivityLogIT.export_holdsTheFilteredEventsAndIsItselfRecorded`, `ActivityLogE2eIT.restaurantOwner_cannotReadThePlatformsLog` | Met |
| A location's disputes are read only by its own managers and the owner; another restaurant's location answers 404. The fee reports across restaurants are for operators only (KAN-234, KAN-235, KAN-236) | `DisputeE2eIT.aLocationsDisputes_areListedForItsOwnManagersAndTheOwner`, `CrossTenantIT`, `FeeReportE2eIT.ownersAndSignedOutCallers_areRefused`, `AuthorizationMatrixIT` | Met |
| Payouts are for owners only (a manager gets 403, another restaurant's location 404); refunds across orders and sales reports show managers only their own locations, and staff nothing (KAN-315, KAN-316, KAN-319) | `PayoutE2eIT.managers_andLocationsWithoutStripe_areRefusedClearly`, `PayoutE2eIT.refundsAcrossOrders_arePagedNewestFirst_andManagersSeeOnlyTheirLocations`, `SalesReportE2eIT.managersSeeOnlyTheirLocations_andStaffNothing` | Met |
| Refused calls by signed-in users are audited, and the audit log can't be changed | `AuditLogIT`, `AuthorizationDeniedLoggerTest`, `RuntimeLoginIT` (KAN-209) | Met |
| Price changes (menu, location and choice), reviews added, hidden, shown or removed, removed printers and order-email settings are audited, and a review can't be dated in the future (KAN-274, KAN-282) | `MenuItemsIT`, `MenuModifiersIT`, `ReviewControllerIT`, `PrinterControllerIT`, `OrderEmailSettingsTest`, `ReviewE2eIT` | Met |
| Password reset and invitation links are separate pools, and the reset email cap is reserved atomically | `PasswordResetIT.forgot_concurrentRequests_respectTheHourlyCap`, `PasswordResetIT.forgot_doesNotInvalidatePendingInvitation`, `PasswordResetIT.resetThroughTheForgotLink_endsThePendingInvitationLinkToo`, `PasswordResetIT.passwordSetThroughTheInvitation_endsThePendingResetLinkToo` (KAN-251) | Met |
| Only a manager or an owner cancels an order that holds a card payment, because that refunds it in full; staff still cancel cash and unpaid orders (KAN-167) | `CancelledOrderPaymentE2eIT.cancellingPaidOrder_takesManager_whileStaffStillCancelCashOrders`, `StaffMemberTest` | Met |
| Every API call takes from an aggregate limit, per signed-in user or per address for anonymous calls, and refused credentials are counted per address, after which that address's anonymous requests get 429 while signed-in requests keep working; invitation emails are capped per restaurant per day and per invitation per hour; audit flooding is bounded. An IPv6 caller counts by its network, not by single address (KAN-167). Requests are counted in memory for the single go-live instance, and in the database for several with `RATE_LIMIT_SHARED=true`; invitation caps are always in the database (KAN-294) | `RateLimitIT`, `RateLimitFilterTest`, `ClientAddressTest`, `FailedAuthenticationRateLimitFilterTest`, `InvitationLimitsTest`, `PlatformMemberE2eIT.resendingOneInvitationTooOften_isRefusedWith429`, `AuditFloodGuardTest` (KAN-252), `DatabaseBucketsIT` (KAN-294) | Met |
| An operator inside a restaurant (KAN-349) sees that restaurant only, reaches only the endpoints listed for them, and is out at once when the hour ends, they leave or sign out, or their account or the restaurant changes; the owner reads who was there and why | `OperatorAccessIT`, `AuthorizationMatrixIT.operatorInsideTenant_reachesOnlyWhatIsListed`, `OperatorAccessE2eIT`, `TokenVersionFilterTest`, `AccessTokenTest.decode_operatorTokens_areNotInterchangeable` | Met |
| An operator refunds or cancels inside a restaurant only with an authenticator code entered just now and a reason, and the owner's log names them for every change and every order they opened (KAN-350) | `AuthorizationMatrixIT.operatorInsideTenant_withOldCode_entersOneBeforeSensitiveRequests`, `OperatorOrderE2eIT`, `OperatorAccessAuditTest` | Met |
| An operator resends a receipt only to the order's own address, a few times a minute, and only an administrator changes a menu; taking a part away needs a fresh authenticator code and a reason (KAN-351, KAN-352) | `OrderReceiptsTest`, `ShippedRateLimitsTest`, `OperatorMenuE2eIT` | Met |
| An operator's list of a restaurant's customers shows masked emails and phone numbers, and opening one is written to the owner's log (KAN-353) | `CustomerE2eIT.operator_findsACustomerMasked_andOpeningThemIsLogged`, `CustomersTest` | Met |
| An operator opens a restaurant's admin with a code that works once, for a minute, in that restaurant only, and never appears in an address; it opens to them no more than their role may do there, which for support and billing is the printers (KAN-408); taking something away there needs a fresh authenticator code and a reason (KAN-354) | `OperatorAccessIT.handover_*`, `OperatorAccessE2eIT.administrator_opensTheAdmin_andWorksThere`, `OperatorAccessE2eIT.supportOperator_opensTheAdmin_forThePrintersOnly`, `AuthorizationMatrixIT.operatorInsideTenant_*` | Met |
| An operator administrator corrects a customer's name and phone, has a password link sent to the customer's own address and deletes the account as the customer could, with a fresh authenticator code and a reason; staff accounts and the sign-in email stay out of reach (KAN-355) | `OperatorGuestE2eIT`, `AuthorizationMatrixIT.operatorInsideTenant_*` | Met |
| The order search matches part of an email or phone number only for owners; other staff and operators type the whole one, as in the customer list (KAN-356) | `OrderQueriesTest.search_findsSignedInCustomersToo_andPartsOfContactsForOwnersOnly`, `OperatorOrderE2eIT` | Met |
| An operator's live order stream ends soon after they leave the restaurant, and sends nothing about orders after that (KAN-406) | `LiveOrderE2eIT.operator_followsTheLocation_untilTheyLeave`, `OrderStreamWriterTest.write_callerNoLongerAllowed_*`, `TokenVersionsTest` | Met |
| Only an operator administrator exports a restaurant's guests, with a fresh authenticator code and a reason, and each export is in the owner's log before the file is sent (KAN-409) | `OperatorSupportE2eIT.administrator_exportsGuestsOnlyWithReason_*`, `OperatorAccessAuditTest.export_*`, `AuthorizationMatrixIT.operatorInsideTenant_*` | Met |
| Operators read a location's payment account and, by role, its payouts; only an operator administrator starts Stripe setup, with a fresh code and a reason, and nobody but the owner connects an existing account (KAN-409) | `OperatorSupportE2eIT.operators_seeThePaymentAccount_*`, `PaymentAccountE2eIT.administrator_startsOnboarding*`, `AuthorizationMatrixIT.operatorInsideTenant_*` | Met |

## Transport and browser

| Item | Evidence | Status |
|---|---|---|
| HSTS on HTTPS, and forwarded headers trusted only from `TRUSTED_PROXIES` | `HttpEdgeIT` | Met |
| Every response carries the security headers: Content-Security-Policy, no framing, no content sniffing, no referrer | `SecurityConfigurationTest.get_anyRequest_carriesSecurityHeaders`, `HttpEdgeE2eIT.apiResponses_carryTheSecurityHeaders` | Met |
| CORS allows only exact, configured origins | `CorsPropertiesTest`, `SecurityConfigurationTest.get_otherOrigin_isRefusedWithoutCorsHeaders` | Met |
| API documentation is off in production | `ApiDocsAccessIT.getOpenApiDocument_docsDisabled_returnsNotFound` | Met |

## Scanning

Owned by KAN-198; listed here so the checklist shows the whole picture.

| Item | Evidence | Status |
|---|---|---|
| Container image (Trivy), secrets in history (Gitleaks), dependencies (Dependabot), code (SonarCloud, DeepSource) on every pull request | Required checks on `main` (`docs/operations/branch-protection.md`) | Met |
| OWASP ZAP API scan against staging, signed in as a tenant user and an operator | KAN-198: `Scan staging for security problems` in `deploy.yml`, after every deploy to staging (`docs/operations/security-scanning.md`). First clean run: Dec 24, 2026, 22:31 UTC, with no high-risk alert and one accepted risk, listed below | Met |

## Manual review before go-live

Done on December 25, 2026, on `main` at `013ac04`, by a reviewer who wrote none of the code:
[go-live security review](reviews/2026-12-25-go-live-review.md). It covered business logic abuse,
authorization on every route, tenant isolation of every table, secrets, uploads and queries built
from text. It found three High problems, fixed with it, and smaller ones, each handled on its own
card.

Whatever merges after `013ac04` is covered by the automated checks above and by review of its own
pull request, not by this review.

## Accepted risks

The owner signed off every entry on December 25, 2026. A new risk needs its own entry and sign-off
before go-live.

| Item | What it means | Closed by | Sign-off |
|---|---|---|---|
| Operator console reachable from any network | While `PLATFORM_ALLOWED_NETWORKS` is empty, anyone can open the operator sign-in, and startup only logs a warning. Getting in still takes a password and an authenticator code, with a lock after repeated wrong tries. Listing the operators' networks closes it | Setting the list | Dec 25, 2026 |
| Anti-forgery cookie readable by the web app | The web app has to read this cookie to send it back, so the scan flags it. It is not a sign-in and opens nothing by itself | Stays by design; KAN-327 tightens it | Dec 25, 2026 |
| Second factor for owners and staff after launch | A stolen owner or staff password is enough to sign in. Leaked passwords are refused, and wrong tries lock the account | KAN-182 | Dec 25, 2026 |
| Database row-level security after launch | Restaurants are kept apart by the application and its tests, without a second guard inside the database | Closed: KAN-181 added it | Dec 25, 2026 |
| Request limits counted in memory | Request rate limits start again when the application restarts, and count per instance. Launch runs one instance; daily lookup budgets and invitation caps are in the database | `RATE_LIMIT_SHARED=true` with a second instance (KAN-294) | Dec 25, 2026 |
| Managers cancel paid orders of any size | A manager's daily refund limit does not count refunds that come from cancelling an order (decided in KAN-253). Each one is in the order's history and the audit log | Owner's decision | Dec 25, 2026 |
| Picture replaced while its upload address is valid | For up to 10 minutes, the manager who uploaded a picture can replace it after it was checked ([picture storage](../operations/picture-storage.md)) | Short lifetime of the address | Dec 25, 2026 |
| Full ASVS 4.0.3 Level 2 matrix after launch | This checklist covers the main areas, not every requirement of the standard | After launch, KAN-180 | Dec 25, 2026 |

The Medium and Low findings of the manual review are not accepted risks. They were all fixed
the same day ([review](reviews/2026-12-25-go-live-review.md#findings-on-their-own-cards)).
