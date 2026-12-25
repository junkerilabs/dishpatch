# Testing the web apps against staging

How to point the storefront, its admin and the operator console at staging
(`https://staging-api.ozonerestro.com.np`) and sign in as each kind of user. The settings below are
in `deploy/.env` in the deploy directory on the staging host; after changing one, restart the app
there with `docker compose -f compose.yaml up -d app`.

## Opening a restaurant's storefront

The storefront (`junkerilabs/dishpatch-storefront`) serves `/api/v1` on its own address and
passes each call to the API at `API_ORIGIN`. Run it on your computer against staging:

```
API_ORIGIN=https://staging-api.ozonerestro.com.np npm run dev
```

Then open `http://<slug>.localhost:3000` for a restaurant's storefront and
`http://<slug>.localhost:3000/admin` for its admin. The part before `.localhost` is the
restaurant's slug, which the storefront sends as `X-Tenant`, so no DNS is needed. The seeded slugs
are listed under "Test sign-ins" below.

- The sign-in cookies (the refresh token and `XSRF-TOKEN`) are `Secure`, `SameSite=Strict` and
  belong to the host that set them. Because the storefront passes the calls on, they are the
  storefront's own cookies. A page that called the API's address directly could not sign in,
  refresh or sign out, even with CORS allowing it.
- Use Chrome or Firefox, which keep `Secure` cookies on `localhost` addresses. Safari doesn't.
- The storefront passes the browser's `Origin` on, so put each address you open in
  `CORS_ALLOWED_ORIGINS`, exactly, for example `http://seed-taco-corner.localhost:3000`.
  `testdata` prints the list for the seeded restaurants. Staging accepts `http://` origins;
  production refuses them.
- A storefront hosted somewhere other than `localhost` finds the restaurant from a verified domain
  instead of the slug. Each restaurant then needs its own domain, added by an operator and
  verified with a DNS TXT record, and pointed at the storefront. The storefront's server must also
  be in the API's `TRUSTED_PROXIES`, and its `TRUSTED_PROXY_HOPS` must be set (its README).
  `testdata` can't set DNS, so seeded restaurants open only on `localhost` until that is done.

### The operator console and other apps

The console, planned at `console-staging.ozonerestro.com.np`, is on another host than the API, so
the same cookie rule applies: it needs `/api` on its own host. Either the console passes calls on
the way the storefront does, or the server's reverse proxy sends `/api` on that host to the app.
Its origin goes in `CORS_ALLOWED_ORIGINS` too. Any other Next.js app can use a rewrite:

```js
// next.config.js
module.exports = {
  async rewrites() {
    return [
      { source: '/api/:path*', destination: 'https://staging-api.ozonerestro.com.np/api/:path*' },
    ];
  },
};
```

Before signing in, an app calls `GET /api/v1/auth/csrf` (operators: `GET
/api/v1/platform/auth/csrf`) and sends the `XSRF-TOKEN` cookie's value back in `X-XSRF-TOKEN` on
each write. Signed-in calls send `Authorization: Bearer <accessToken>`.

## Bot check

`GET /api/v1/client-config` gives the widget's key as `turnstileSiteKey`. Staging uses
Cloudflare's public test keys (environments.md, "Staging extras"): the widget passes on any host,
`localhost` included, and its token goes in `X-Turnstile-Token`. Production's real keys accept
tokens only from the hosts in `CORS_ALLOWED_ORIGINS` and the restaurant's own domains.

## Emails

Staging sends every email to Mailpit, whose inbox listens only on the server
(`127.0.0.1:${MAIL_UI_PORT:-8025}`). Open it from your computer through SSH:

```
ssh -L 8025:127.0.0.1:8025 <user>@<staging host>
```

then browse to `http://localhost:8025`.

The links in emails come from these settings, each with `?token=...` added. No seeded restaurant
has a verified domain, so every restaurant's emails use the same full URL (KAN-297). Point them at
the rehearsal restaurant's storefront, for example `http://<rehearsal slug>.localhost:3000`, and
for a link from another restaurant change the host to that restaurant's slug, keeping the path and
the token. The pages must match the storefront's; these are the paths the API expects by default:

| Setting | Path |
|---|---|
| `PASSWORD_RESET_URL` | `/reset-password` |
| `INVITATION_URL` | `/accept-invite` |
| `EMAIL_VERIFICATION_URL` | `/verify-email` |
| `EMAIL_CHANGE_URL` | `/confirm-email` |
| `GUEST_ORDER_URL` | `/orders/lookup` |
| `OPERATOR_INVITATION_URL` | the console's page for a new operator; empty means nobody can be invited |

## Stripe

Staging uses Stripe in test mode. Only the rehearsal restaurant's location has finished
onboarding (Dec 24, 2026), so it is the one that takes card payments. Pay with Stripe's test card
`4242 4242 4242 4242`, any future date and any CVC. The other four show their menus and take
orders up to payment; each takes cards once its owner starts onboarding in the admin and finishes
Stripe's test form. Stripe then sends the owner back to `STRIPE_ONBOARDING_RETURN_URL`,
`STRIPE_ONBOARDING_REFRESH_URL` or `STRIPE_OAUTH_REDIRECT_URL`; point them at the admin's payments
pages under `/admin` the same way as the email links.

## Test sign-ins

`scripts/staging-rehearsal.sh` makes them on the staging host, from the deploy directory:

1. `location` (once, launch-rehearsal.md) creates the rehearsal restaurant, its owner and a
   location.
2. `testdata` adds four more restaurants as the operator (it asks for the operator's password and
   authenticator code), opens all five locations around the clock, gives each a menu, and adds a
   manager, a staff member and three customers. Each part runs once; a later run adds only what is
   missing and doesn't ask for the operator again.

| Restaurant | Slug | Sign-ins |
|---|---|---|
| Rehearsal | from `location` (`TENANT_SLUG`) | owner, manager, staff, customer |
| Himalaya Kitchen | `seed-himalaya-kitchen` | owner, customer |
| Taco Corner | `seed-taco-corner` | owner, customer |
| Pasta House | `seed-pasta-house` | owner |
| Sushi Bar | `seed-sushi-bar` | owner |

That is ten sign-ins. Their emails and passwords are in `.rehearsal-state` in the deploy directory,
readable only by the deploy user: `OWNER_*`, `MANAGER_*`, `STAFF_*` and `CUSTOMER_*` for the
rehearsal restaurant, and `R2_` to `R5_` in front of the others' keys. The operator signs in with
their own email, password and authenticator code.

## What staging can't do yet

- **Photo uploads** answer 503 until an S3-compatible bucket and its keys are set
  (picture-storage.md).
- **Delivery orders and address lookups** answer 503 unless `GOOGLE_MAPS_SERVER_KEY` is set;
  pickup orders don't need it.
- **Printing** is paused, so accepted orders print nothing.
