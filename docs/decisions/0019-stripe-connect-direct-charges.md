# 19. Take card payments as Stripe Connect direct charges on each restaurant's account

- **Status:** Accepted
- **Date:** 2026-12-21
- **Story:** KAN-213

## Context

Until now each location stored its own Stripe secret key (KAN-110), encrypted, and Dishpatch
called Stripe with it. That leaves Dishpatch holding restaurants' secret keys, gives it no way to
collect its own fee, and leaves every restaurant to set up Stripe alone. The product owner decided
on Dec 21 to move to Stripe Connect before go-live (plan doc "Stripe Connect payments for
Dishpatch"), and set the platform account up in test mode the same day.

## Options considered

| Option | For | Against |
| --- | --- | --- |
| Direct charges on the restaurant's connected account | The restaurant is the merchant of record and sees every charge, refund and dispute in its own full Stripe Dashboard; Stripe collects its fees from the restaurant and carries losses | Dishpatch must pass the connected account on every call and sync what restaurants do in their Dashboard |
| Destination charges from the platform | One balance to reason about | Dishpatch becomes the merchant of record and carries disputes and losses; restaurants lose their own Dashboard view |
| Keep per-location secret keys | Already built | No platform fee, secrets held for every restaurant, no hosted onboarding |

## Decision

Payments are direct charges on each location's connected account, created with one platform
`StripeClient` and the `Stripe-Account` header.

- Connected accounts are v2 accounts with Stripe as fee collector and loss collector and the full
  Stripe Dashboard. These are fixed for an account once it is created.
- Dishpatch's fee is charged as `application_fee_amount`, worked out by `OnlineOrderingFees`
  (ADR 0017 rounding, long cents). Cash and $0 orders carry no fee but are counted.
- A refund returns the matching share of the application fee (`refund_application_fee=true`);
  refunds made in the restaurant's Dashboard sync back by webhook and Dishpatch returns its share
  through the Fee Refunds API.
- A lost dispute returns the remaining application fee to the restaurant; a won dispute keeps it;
  nothing is ever returned twice.
- The platform keys and both webhook signing secrets are configuration
  (`dishpatch.stripe.platform.*`, from `STRIPE_SECRET_KEY`, `STRIPE_PUBLISHABLE_KEY`,
  `STRIPE_WEBHOOK_SECRET`, `STRIPE_CONNECT_WEBHOOK_SECRET`, and `STRIPE_CONNECT_CLIENT_ID` only for
  OAuth), checked when the application starts. No restaurant secret key is read for new work.

Stripe references: [Direct charges](https://docs.stripe.com/connect/direct-charges),
[Collect application fees](https://docs.stripe.com/connect/direct-charges#collect-fees),
[Connect webhooks](https://docs.stripe.com/connect/webhooks),
[Refund application fees](https://docs.stripe.com/api/fee_refunds).

## Consequences

- KAN-214 onboards locations and stores only the connected account id; KAN-215 moves every call to
  the platform client; KAN-217 replaces the per-location webhook endpoint with a Connect endpoint
  and a platform endpoint; KAN-223, KAN-224 and KAN-226 follow the fee rules above.
- KAN-232 drops the per-location key table and its code once KAN-215 and KAN-217 removed the last
  readers.
- `StripePlatformPropertiesTest` checks that the application refuses to start without the platform
  values, with a malformed key or with a live key beside a test key.
- Reversing it means re-onboarding every restaurant, so it is costly once restaurants are live.
