# Testing the web apps against staging

How to point the storefront, the admin app and the operator console at staging
(`https://staging-api.ozonerestro.com.np`) and sign in as each kind of user. The settings below are
in `deploy/.env` in the deploy directory on the staging host; after changing one, restart the app
there with `docker compose -f compose.yaml up -d app`.

## Reaching the API from a browser

Serve the app from its dev server and proxy `/api` to staging, keeping the paths as they are. With
Vite:

```js
// vite.config.js
export default {
  server: {
    proxy: {
      '/api': { target: 'https://staging-api.ozonerestro.com.np', changeOrigin: true },
    },
  },
};
```

The app then calls `/api/v1/...` on its own origin. This is needed because the refresh-token
cookie and the `XSRF-TOKEN` cookie are `Secure`, `SameSite=Strict` and belong to the API's host
only. Called straight from another site, the browser doesn't send the refresh cookie and the page
can't read `XSRF-TOKEN`, so sign-in, refresh and sign-out are refused even when CORS allows the
origin. Through the proxy they are the app's own cookies.

- Use Chrome or Firefox, which keep `Secure` cookies on `http://localhost`. Safari doesn't: there,
  serve the dev server over HTTPS.
- The browser still sends its `Origin` on writes and the proxy passes it on, so the app's origin
  must be in `CORS_ALLOWED_ORIGINS`, for example `http://localhost:5173` (Vite's default). Staging
  accepts `http://` origins; production refuses them.
- A deployed UI on Vercel works the same way: a rewrite in its `vercel.json` passes `/api` to
  staging, and its origin (such as `https://<project>.vercel.app`) goes in `CORS_ALLOWED_ORIGINS`.

  ```json
  { "rewrites": [{ "source": "/api/:path*", "destination": "https://staging-api.ozonerestro.com.np/api/:path*" }] }
  ```
- Every tenant call sends the restaurant's slug in `X-Tenant`. Before signing in, the app calls
  `GET /api/v1/auth/csrf` (operators: `GET /api/v1/platform/auth/csrf`) and sends the
  `XSRF-TOKEN` cookie's value back in `X-XSRF-TOKEN` on each write. Signed-in calls send
  `Authorization: Bearer <accessToken>`.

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

The links in emails come from these settings, each with `?token=...` added. The test restaurant
has no storefront domain of its own, so the full URL is used (KAN-297). Point them at the app
you're testing, for example:

| Setting | Page |
|---|---|
| `PASSWORD_RESET_URL` | `http://localhost:5173/reset-password` |
| `INVITATION_URL` | `http://localhost:5173/accept-invite` |
| `EMAIL_VERIFICATION_URL` | `http://localhost:5173/verify-email` |
| `EMAIL_CHANGE_URL` | `http://localhost:5173/confirm-email` |
| `GUEST_ORDER_URL` | `http://localhost:5173/orders/lookup` |
| `OPERATOR_INVITATION_URL` | the console's page for a new operator; empty means nobody can be invited |

## Stripe

Staging uses Stripe in test mode, and the test restaurant's location finished onboarding on
Dec 24, 2026. Pay with Stripe's test card `4242 4242 4242 4242`, any future date and any CVC.
After onboarding, Stripe sends the owner back to `STRIPE_ONBOARDING_RETURN_URL`,
`STRIPE_ONBOARDING_REFRESH_URL` or `STRIPE_OAUTH_REDIRECT_URL`; point them at the admin app's pages
the same way as the email links.

## Test sign-ins

`scripts/staging-rehearsal.sh` makes them on the staging host, from the deploy directory:

1. `location` (once, launch-rehearsal.md) creates the test restaurant, its owner and a location.
2. `testdata` opens that location around the clock, adds a small menu, and adds a manager, a staff
   member and a confirmed customer. Each part runs once; a later run adds only what is missing.

The emails and passwords are in `.rehearsal-state` in the deploy directory, readable only by the
deploy user (`OWNER_*`, `MANAGER_*`, `STAFF_*`, `CUSTOMER_*`, and `TENANT_SLUG` for `X-Tenant`).
The operator signs in with their own email, password and authenticator code.

## What staging can't do yet

- **Photo uploads** answer 503 until an S3-compatible bucket and its keys are set
  (picture-storage.md).
- **Delivery orders and address lookups** answer 503 unless `GOOGLE_MAPS_SERVER_KEY` is set;
  pickup orders don't need it.
- **Printing** is paused, so accepted orders print nothing.
