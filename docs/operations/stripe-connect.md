# Stripe Connect setup

Dishpatch takes card payments as Stripe Connect direct charges on each restaurant's connected
account (ADR 0019). This page lists the values the backend needs and where they come from. Never
paste a value into chat, an issue or a commit: put it in the environment or in GitHub's secrets.

## Values

| Environment variable | What it is | Where to find it (test mode on) | Needed by |
| --- | --- | --- | --- |
| `STRIPE_SECRET_KEY` | Platform secret key (`sk_test_...`), or a restricted key (`rk_test_...`) | Developers > API keys > Secret key | The running app; already a GitHub Actions secret |
| `STRIPE_PUBLISHABLE_KEY` | Platform publishable key (`pk_test_...`), handed to Stripe.js | Developers > API keys > Publishable key | The running app; already a GitHub Actions secret |
| `STRIPE_WEBHOOK_SECRET` | Signs events about the platform's own account (`whsec_...`) | Developers > Webhooks > the endpoint listening to "Your account" > Signing secret | The running app |
| `STRIPE_CONNECT_WEBHOOK_SECRET` | Signs events about connected accounts (`whsec_...`) | Developers > Webhooks > the endpoint listening to "Connected accounts" > Signing secret | The running app |
| `STRIPE_CONNECT_CLIENT_ID` | Connect client id (`ca_...`) | Settings > Connect > Onboarding options > OAuth | The running app, to let restaurants connect an existing Stripe account (KAN-220); empty turns that off |

The application refuses to start without the first four, with a malformed value, or with a live
key beside a test key. Tests use placeholders from `src/test/resources/config/application.yml` and
answer Stripe from a stub, so CI needs none of these to run the test suite.

## Webhook endpoints

Register two endpoints in Developers > Webhooks:

- `https://<api host>/webhooks/stripe/connect`, listening to events on connected accounts:
  `payment_intent.*`, `charge.dispute.created`, `refund.*`, `charge.refund.updated`,
  `account.updated` and `account.application.deauthorized`. The last two keep each location's
  account status current: when Stripe turns charges off or the restaurant disconnects, online card
  checkout is refused and cash ordering still works.
- `https://<api host>/webhooks/stripe/platform`, listening to events on your account
  (`application_fee.created`, `application_fee.refunded`).

Each endpoint has its own signing secret; copy each into its variable above. The app finds the
location from the connected account the event names; an event for an account no location has is
kept aside, not processed ([runbook](runbooks.md#stripe-webhook-failures-and-replays)). For local work, the
Stripe CLI can forward events: `stripe listen --forward-connect-to localhost:8080/webhooks/stripe/connect`
prints a signing secret for that session.

## Restaurants with an existing Stripe account

New restaurants use hosted onboarding. A restaurant that already has its own Stripe account can
connect it instead and keep its bank details and payout history (KAN-220):

1. In Settings > Connect > Onboarding options > OAuth, turn on OAuth for standard accounts and copy
   the client id into `STRIPE_CONNECT_CLIENT_ID`.
2. Under Redirects, add the admin app page in `STRIPE_OAUTH_REDIRECT_URL`. Stripe sends the owner
   back there with `code` and `state`, or with `error` when they decline, and the page posts them
   to `POST /api/v1/admin/locations/{locationId}/payments/connect-existing/complete`.

Each link's state works once, for the owner who asked, for 15 minutes. Only the connected account's
id is kept from Stripe's answer.

## Going live

Repeat the steps with test mode off and the live values. Live and test values must never be mixed.
