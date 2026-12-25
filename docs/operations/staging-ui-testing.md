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
are listed under "Test restaurants" below.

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

## Test restaurants

`scripts/staging-rehearsal.sh` makes them on the staging host, from the deploy directory:

1. `location` (once, launch-rehearsal.md) creates the rehearsal restaurant, its owner and a
   location.
2. `testdata` adds four more restaurants and makes all five look like real ones: each location
   open around the clock, a menu with a photo and a description on every dish, and a published
   website, with its own theme, header, top and footer and a filled home page (story, featured
   dishes, offer, gallery, questions and locations). It also adds a manager, a staff member and
   three customers.

Only an operator creates restaurants and picks their look, so `testdata` asks for the operator's
password and authenticator code while either is left to do. Owners publish their own home pages
with the sign-ins the step saved. Each part runs once, and a later run does only what is missing:
on restaurants an earlier version of the step made, it adds the photos to the dishes already
there (renaming the few dishes and menus it called something else, so nothing is doubled), then picks the looks and publishes the home
pages. It also renames the rehearsal restaurant to Momo House; its slug stays the same.

| Restaurant | Slug | Look (theme, header, top, footer) | Sign-ins |
|---|---|---|---|
| Momo House | from `location` (`TENANT_SLUG`) | HIMAL, info strip, changing photos, columns | owner, manager, staff, customer |
| Himalaya Kitchen | `seed-himalaya-kitchen` | HIMAL, centered, still photo, big name | owner, customer |
| Taco Corner | `seed-taco-corner` | CORNER, floating, changing photos, order button | owner, customer |
| Pasta House | `seed-pasta-house` | TABLE, over photo, still photo, columns | owner |
| Sushi Bar | `seed-sushi-bar` | TABLE, minimal, changing photos, simple | owner |

The storefront draws only the HIMAL, CORNER and TABLE themes so far, and shows any other as HIMAL,
so the five share those three. The home pages leave out reviews and rewards: the storefront shows
only real reviews from orders, and rewards need a loyalty programme.

That is ten sign-ins. Their emails and passwords are in `.rehearsal-state` in the deploy directory,
readable only by the deploy user: `OWNER_*`, `MANAGER_*`, `STAFF_*` and `CUSTOMER_*` for the
rehearsal restaurant, and `R2_` to `R5_` in front of the others' keys. The operator signs in with
their own email, password and authenticator code.

### Photos

Photo uploads need a bucket staging doesn't have, so the dishes and home pages use photos at
their public `https` addresses, which the API and the storefront both take. They come from the
public repository `feedmejefferson/images`, pinned to commit `cedc596c`, which keeps each photo's
source and licence beside it. Every photo used here was published on Pexels before November 2018,
when Pexels photos were released under CC0 (public domain), and the repository marks each one
Public Domain. They are 525 pixels wide, so a wide top photo looks soft on a large screen. To use
other photos, change `SEED_PHOTOS` and the photo numbers in the script; nothing is stored in this
repository.

| Photo | Title | Source |
|---|---|---|
| 0000002 | Appetizers | https://www.pexels.com/photo/5317 |
| 0000004 | Chicken Burrito | https://www.pexels.com/photo/461198 |
| 0000024 | Spaghetti Bolognese | https://www.pexels.com/photo/8500 |
| 0000032 | Free stock photo of alcohol, blur, cuisine | https://www.pexels.com/photo/390403 |
| 0000064 | Person Holding Pastry Dishes on White Ceramic Plates | https://www.pexels.com/photo/262978 |
| 0000079 | Green Brown and Black Bar B Q | https://www.pexels.com/photo/72160 |
| 0000111 | California Maki on Black Plate | https://www.pexels.com/photo/359993 |
| 0000112 | Maki Sushi roll | https://www.pexels.com/photo/357756 |
| 0000170 | Maki and Nigiri Sushi | https://www.pexels.com/photo/248444 |
| 0000213 | Pasta With Sauce in the Plate | https://www.pexels.com/photo/14737 |
| 0000271 | Grilling Kebab | https://www.pexels.com/photo/53148 |
| 0000290 | Barbecues in Charcoal Grill | https://www.pexels.com/photo/533325 |
| 0000320 | Wine Poured in Long-stem Glass | https://www.pexels.com/photo/290316 |
| 0000360 | Tofu Pad Thai | https://www.pexels.com/photo/46247 |
| 0000387 | Person Holding Wine Bottle | https://www.pexels.com/photo/374073 |
| 0000436 | Spaghetti Dish | https://www.pexels.com/photo/41320 |
| 0000440 | Shallow Focus Photo of Pasta | https://www.pexels.com/photo/546945 |
| 0000472 | Green Tea | https://www.pexels.com/photo/230477 |
| 0000478 | Pasta penne with tomato and rucola | https://www.pexels.com/photo/6461 |
| 0000531 | Sliced Cake on Plate | https://www.pexels.com/photo/373066 |
| 0000556 | Deep Fried Dumplings Dish | https://www.pexels.com/photo/357809 |
| 0000581 | Free stock photo of asian food, chopsticks, dinner | https://www.pexels.com/photo/80841 |
| 0000597 | Sushi and Fried Fish | https://www.pexels.com/photo/9210 |
| 0000675 | Inside-Out Maki Sushi | https://www.pexels.com/photo/327172 |
| 0000694 | Person Holding a Chopsticks and Picking a Noodles in Black B | https://www.pexels.com/photo/74153 |
| 0000743 | Free stock photo of cheese, dish, food | https://www.pexels.com/photo/58722 |
| 0000749 | White Ceramic Bowl and Plate | https://www.pexels.com/photo/213939 |
| 0000767 | Burrito | https://www.pexels.com/photo/580611 |
| 0000781 | Fried Spring Rolls and Dumplings | https://www.pexels.com/photo/218769 |
| 0000806 | Green Tea | https://www.pexels.com/photo/229493 |
| 0000837 | Red Ceramic Mug on Gray Wooden Surface | https://www.pexels.com/photo/261568 |
| 0000902 | Lunch | https://www.pexels.com/photo/5944 |
| 0001758 | Cooked Rice and Curry Food Served on White Plate | https://www.pexels.com/photo/674574 |
| 0001777 | Person Holding Chopsticks and White Ceramic Bowl | https://www.pexels.com/photo/674576 |
| 0001843 | Salmon sashimi | https://www.pexels.com/photo/629093 |
| 0001955 | Red Vegetable Fruit Juice | https://www.pexels.com/photo/236416 |

## What staging can't do yet

- **Photo uploads** answer 503 until an S3-compatible bucket and its keys are set
  (picture-storage.md).
- **Delivery orders and address lookups** answer 503 unless `GOOGLE_MAPS_SERVER_KEY` is set;
  pickup orders don't need it.
- **Printing** is paused, so accepted orders print nothing.
