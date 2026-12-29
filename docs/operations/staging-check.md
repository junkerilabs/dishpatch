# Staging check

After each staging deploy, the `Check staging` job in `.github/workflows/deploy.yml` drives the
deployed API over real HTTP the way the UI would (KAN-201). It runs `StagingApiCheck`, a JUnit
class in `src/test/java/dev/manish/dishpatch/e2e`, on the staging runner, and checks every answer
against the commit's OpenAPI document. Production waits for it once it runs.

It is API-only: the browser suite that drives the UI comes after launch (KAN-295).

## What it does

1. **Onboarding:** a platform operator signs in with the password and the authenticator code,
   creates a restaurant, invites its owner and adds a location. The owner sets a password from the
   invitation email in Mailpit and signs in. The restaurant is then suspended, so runs don't add
   live storefronts.
2. **An order, from sign-up to the kitchen**, at the rehearsal restaurant (launch-rehearsal.md),
   which is onboarded with Stripe in test mode:
   - The owner opens the location around the clock and sets kitchen tickets to print when an order
     is accepted (one copy).
   - A fake printer connects to the broker over TLS on 8883 as the test printer. If the printer is
     new it is added; if it is not claimed, it is claimed with the code it prints.
   - The owner adds a menu item for this run; it is archived at the end.
   - A customer signs up (with Cloudflare's test response), confirms the email from Mailpit, signs in,
     and sees the item on the public menu.
   - The customer enters Stripe's test Visa (`pm_card_visa`) before ordering: it is made into a
     confirmation token on the connected account the public location names, as Stripe.js would. The
     check refuses any key that is not a test-mode key. The customer then places a pickup order paid
     online and pays for it with that token.
   - Once Stripe's `payment_intent.succeeded` event reaches staging, the order is paid and accepted
     automatically (KAN-306, on by default), which prints the kitchen ticket on the fake printer.
     The owner starts the order (`PATCH /api/v1/orders/{id}/status`, KAN-296).

## Staging setup it needs

- **Stripe events:** Stripe must be able to deliver Connect events to
  `/webhooks/stripe/connect`, or the order never counts as paid and the check fails at that step.
  Staging is behind a home router, so it needs forwarding, such as a Stripe CLI service running
  `stripe listen --forward-connect-to` to the app, whose signing secret is
  `STRIPE_CONNECT_WEBHOOK_SECRET`.
- **Turnstile:** staging's `.env` uses Cloudflare's always-pass test keys, and the repository
  variable `STAGING_TURNSTILE_RESPONSE` holds Cloudflare's documented dummy response for them, so
  the sign-up and sign-in steps pass. Production keeps real keys, which refuse that response.
- **Printing:** `PRINTING_ENABLED=true`, the `printing` profile, a broker certificate the JVM trusts
  for `MQTT_HOST` (the app connects the same way), and the test printer's account in
  `MQTT_PRINTER_ACCOUNTS`.
- **Rehearsal restaurant:** `.rehearsal-state` in the deploy directory's `deploy/` folder, from
  `staging-rehearsal.sh location`, with the location's Stripe onboarding finished.

## Settings

The job reads ports, `MQTT_HOST` and the rehearsal restaurant from `deploy/.env` and
`deploy/.rehearsal-state` in the deploy directory: the `DEPLOY_DIR` variable, or `/opt/dishpatch`
when it isn't set, the same default as the deploy itself. The rest are secrets in the `staging` environment on GitHub:

| Secret | What it is |
|---|---|
| `STAGING_OPERATOR_EMAIL` | A platform operator's email |
| `STAGING_OPERATOR_PASSWORD` | Their password |
| `STAGING_OPERATOR_TOTP_KEY` | The base32 key of their authenticator, shown when it was set up |
| `STAGING_PRINTER_CPU_ID` | The test printer's CPU id, also its broker account |
| `STAGING_PRINTER_PASSWORD` | That account's password in `MQTT_PRINTER_ACCOUNTS` |
| `STRIPE_SECRET_KEY` | The platform's Stripe test-mode secret key (already a repository secret) |

The repository variable `STAGING_TURNSTILE_RESPONSE` holds Cloudflare's dummy Turnstile response
from its testing documentation. Set the repository variable `STAGING_CHECK` to `true` once these
are in place. Until then the job is
skipped and doesn't hold production back.

## Running it by hand

On the staging host, from a checkout of the deployed commit, export the variables listed in
`StagingSettings` (each is named there and in the job), then:

```
./mvnw -B test-compile surefire:test -Dtest=StagingApiCheck -Dsurefire.failIfNoSpecifiedTests=false
```

Without `STAGING_URL` the class is skipped, which is why ordinary builds never run it. A missing or
wrong setting fails at the start with every problem named and no value shown.

## When it fails

The job keeps the JUnit report as the `staging-check-report` artifact for 14 days. Each wait names
what it waited for: an email in Mailpit, the claim code page, the payment event, or the kitchen
ticket. A failed wait for the payment event almost always means Stripe events aren't reaching
staging.
