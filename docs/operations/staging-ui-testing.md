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

- The sign-in cookies (the refresh token, `__Host-XSRF-TOKEN` and its old name `XSRF-TOKEN`) are `Secure`, `SameSite=Strict` and
  belong to the host that set them. Because the storefront passes the calls on, they are the
  storefront's own cookies. A page that called the API's address directly could not sign in,
  refresh or sign out, even with CORS allowing it.
- Use Chrome or Firefox, which keep `Secure` cookies on `localhost` addresses. Safari doesn't.
- The storefront passes the browser's `Origin` on, so each address you open has to be in
  `CORS_ALLOWED_ORIGINS`, exactly, for example `http://seed-taco-corner.localhost:3000`.
  `testdata` adds the seeded restaurants' addresses that are missing (see "Test restaurants") and
  prints the list. Staging accepts `http://` origins; production refuses them.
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
/api/v1/platform/auth/csrf`) and sends the `__Host-XSRF-TOKEN` cookie's value back in
`X-XSRF-TOKEN` on each write. Browsers may drop a `__Host-` cookie on a plain `http://localhost`
address, so an app falls back to `XSRF-TOKEN`, which holds the same value. Signed-in calls send `Authorization: Bearer <accessToken>`.

## Bot check

`GET /api/v1/client-config` gives the widget's key as `turnstileSiteKey`. Staging uses
Cloudflare's public test keys (environments.md, "Staging extras"): the widget passes on any host,
`localhost` included, and its token goes in `X-Turnstile-Token`. Production's real keys accept
tokens only from the hosts in `CORS_ALLOWED_ORIGINS` and the restaurant's own domains.

Send a token with every `POST /api/v1/auth/login`. The API reads it after refused sign-ins, and
always once `TURNSTILE_EVERY_SIGN_IN` is on. The operator console does the same with `POST
/api/v1/platform/auth/login`, whose setting is `TURNSTILE_OPERATOR_SIGN_IN`. A token works once, so
reset the widget for the next try.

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

## Paying for test orders

Every seeded location takes payment at pickup, so an order can be placed and finished at any of
them without a card. Card payment needs the restaurant's own Stripe account, in test mode on
staging. Only the rehearsal restaurant (Momo House) has started one, and its sign-up isn't
finished: Stripe still wants an ID number. To finish it, run `staging-rehearsal.sh payments`, open
the link it prints and enter Stripe's test ID number `000000000` where Stripe asks for one. Then
pay with Stripe's test card `4242 4242 4242 4242`, any future date and any CVC.

The other restaurants take cards once their owner starts the Stripe sign-up in the admin and
finishes Stripe's test form the same way. Stripe then sends the owner back to
`STRIPE_ONBOARDING_RETURN_URL`, `STRIPE_ONBOARDING_REFRESH_URL` or `STRIPE_OAUTH_REDIRECT_URL`;
point them at the admin's payments pages under `/admin` the same way as the email links. Until a
restaurant's Stripe account can take charges, don't expect its checkout to offer a card.

## Test restaurants

`scripts/staging-rehearsal.sh` makes them on the staging host, from the deploy directory:

1. `location` (once, launch-rehearsal.md) creates the rehearsal restaurant, its owner and a
   location.
2. `testdata` adds 16 more restaurants, so each of the first 17 themes has one (TIFFIN, DUM and
   CHOWK have none), and makes them all look like real ones: each location open around the clock and
   taking payment at pickup, a menu with a photo and a description on every dish, and a published
   website with its own theme, header, top and footer and a filled home page (story, featured
   dishes, offer, gallery, questions and locations). It also adds a manager, a staff member and
   three customers.

Only an operator creates restaurants and picks their look, so `testdata` asks for the operator's
password and authenticator code while either is left to do. Owners publish their own home pages
with the sign-ins the step saved. Each part runs once, and a later run does only what is missing,
deleting nothing:

- On restaurants an earlier version of the step made, it adds photos to the dishes already there
  (renaming the few dishes and menus it called something else, so nothing is doubled) and
  publishes the home pages it hasn't.
- The state file records the look each restaurant was given. Where that differs from the look
  above, the run picks the new one in place, so the five restaurants from Dec 25 change theme.
- It turns on payment at pickup where a location doesn't take it yet, keeping its other settings.
- It renames the rehearsal restaurant to Momo House; its slug stays the same.

Before anything else, `testdata` checks that `CORS_ALLOWED_ORIGINS` in `.env` lists each
restaurant's `http://<slug>.localhost:3000`. If any are missing, it copies `.env` to
`.env.before-testdata-<time>`, adds them after the values already there, restarts the app and waits
until it is ready, then seeds. If the app doesn't come back, it puts the copy back and stops. It
prints no secrets.

The operator's part runs in well under a minute, inside the operator's five-minute access token
and the 300 calls a minute each signed-in user may make. Sign-ins and new passwords are limited
per address (10 a minute and 10 in 15 minutes), and the run makes them all from the server, so a
run that adds many restaurants waits when the API asks and then carries on. Adding the twelve new
restaurants takes a few minutes for that reason.

| Restaurant | Slug | Food | Look (theme, header, top, footer) | Sign-ins |
|---|---|---|---|---|
| Momo House | from `location` (`TENANT_SLUG`) | Nepali | HIMAL, floating, changing photos, columns | owner, manager, staff, customer |
| Himalaya Kitchen | `seed-himalaya-kitchen` | Nepali | TAMARIND, centered, still photo, big name | owner, customer |
| Taco Corner | `seed-taco-corner` | Mexican | COMAL, floating, changing photos, order button | owner, customer |
| Pasta House | `seed-pasta-house` | Italian | FORNO, centered, still photo, order button | owner |
| Sushi Bar | `seed-sushi-bar` | Japanese | KAITO, minimal, changing photos, simple | owner |
| Neon Slice | `seed-neon-slice` | Pizza | MARQUEE, floating, changing photos, big name | owner |
| Oak and Ember | `seed-oak-and-ember` | Steakhouse | TABLE, centered, still photo, simple | owner |
| Green Pantry | `seed-green-pantry` | Deli | PANTRY, classic, still photo, columns | owner |
| Stack Burgers | `seed-stack-burgers` | Burgers | STACK, classic, still photo, big name | owner |
| Rise Bakehouse | `seed-rise-bakehouse` | Bakery | BAKEHOUSE, centered, changing photos, simple | owner |
| Sprout Kitchen | `seed-sprout-kitchen` | Plant-based | SPROUT, minimal, still photo, columns | owner |
| Roadside Detour | `seed-roadside-detour` | Street food | DETOUR, info strip, changing photos, order button | owner |
| Corner Diner | `seed-corner-diner` | Diner | CORNER, info strip, still photo, columns | owner |
| Red Lantern | `seed-red-lantern` | Chinese | LANTERN, over photo, still photo, big name | owner |
| Olea Taverna | `seed-olea-taverna` | Greek | OLEA, classic, changing photos, columns | owner |
| Hickory Smokehouse | `seed-hickory-smokehouse` | Barbecue | SMOKE, floating, still photo, big name | owner |
| Saigon Street Kitchen | `seed-saigon-street` | Vietnamese | SAIGON, classic, still photo, simple | owner |

The storefront (main at `54d3ccb`) draws HIMAL, CORNER, TABLE, MARQUEE, STACK, SMOKE, FORNO,
COMAL and SAIGON. Until it draws the other eight, their restaurants show as HIMAL with their own
header, top and footer. Where the theme is drawn, the restaurant uses the header and footer of its
design board (the storefront's `theme/looks.ts`), with photos in place of a video top. The home
pages leave out reviews and rewards: the storefront shows only real reviews from orders, and
rewards need a loyalty programme.

That is 22 sign-ins: 17 owners, a manager, a staff member and three customers. Their emails and
passwords are in `.rehearsal-state` in the deploy directory, readable only by the deploy user:
`OWNER_*`, `MANAGER_*`, `STAFF_*` and `CUSTOMER_*` for the rehearsal restaurant, and `R2_` to
`R17_` in front of the others' keys. The operator signs in with their own email, password and
authenticator code.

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
| 0000006 | Salmon with side salad | https://www.pexels.com/photo/46239 |
| 0000008 | Bacon Cheeseburger with Steak Fries | https://www.pexels.com/photo/70497 |
| 0000009 | Pancakes with Caramel Sauce and Fruit | https://www.pexels.com/photo/376464 |
| 0000010 | Pizza, Salad, Potatoes | https://www.pexels.com/photo/8313 |
| 0000022 | Grilled Chicken Wings | https://www.pexels.com/photo/106343 |
| 0000024 | Spaghetti Bolognese | https://www.pexels.com/photo/8500 |
| 0000032 | Free stock photo of alcohol, blur, cuisine | https://www.pexels.com/photo/390403 |
| 0000039 | Person Eating Using Chopsticks | https://www.pexels.com/photo/33162 |
| 0000041 | Steak with steamed vegetables and pan sauce | https://www.pexels.com/photo/299347 |
| 0000047 | Grilled Meat | https://www.pexels.com/photo/410648 |
| 0000052 | Burger With Ham Ketchup | https://www.pexels.com/photo/103886 |
| 0000064 | Person Holding Pastry Dishes on White Ceramic Plates | https://www.pexels.com/photo/262978 |
| 0000079 | Green Brown and Black Bar B Q | https://www.pexels.com/photo/72160 |
| 0000080 | Person Grilling Meats | https://www.pexels.com/photo/8572 |
| 0000087 | Meat Tomato and Cheese Burger | https://www.pexels.com/photo/161519 |
| 0000096 | Eggs and Pancakes Breakfast with Coffee | https://www.pexels.com/photo/101533 |
| 0000098 | Roast Beef with Vegetables | https://www.pexels.com/photo/299348 |
| 0000105 | Pizza with Pepperoni, Mushrooms, Oilive and Pepper | https://www.pexels.com/photo/2232 |
| 0000111 | California Maki on Black Plate | https://www.pexels.com/photo/359993 |
| 0000112 | Maki Sushi roll | https://www.pexels.com/photo/357756 |
| 0000127 | Pizza with Corn, Tomatoes and Olives | https://www.pexels.com/photo/7658 |
| 0000134 | Kimchi Fried Rice with Fried Egg | https://www.pexels.com/photo/53121 |
| 0000146 | Fried Eggs, Toast and baked beans Breakfast with coffee | https://www.pexels.com/photo/103124 |
| 0000149 | Grilled Ham | https://www.pexels.com/photo/161533 |
| 0000153 | Kebab | https://www.pexels.com/photo/8544 |
| 0000165 | Carrots Tomatoes Vegetables and Other Fruits | https://www.pexels.com/photo/33307 |
| 0000170 | Maki and Nigiri Sushi | https://www.pexels.com/photo/248444 |
| 0000174 | Pizza | https://www.pexels.com/photo/16495 |
| 0000183 | Person Eating Pizza | https://www.pexels.com/photo/9708 |
| 0000189 | Cheese Plate with accoutrements | https://www.pexels.com/photo/302457 |
| 0000195 | Free stock photo of bread, food, fresh | https://www.pexels.com/photo/263168 |
| 0000202 | Free stock photo of beef, cuisine, cutlery | https://www.pexels.com/photo/299351 |
| 0000204 | Bread With Guacamole, Parsley Leaves, Onions, and Eggs on Pl | https://www.pexels.com/photo/236813 |
| 0000207 | Gray Stainless Steel Knife Between Broccoli and Carrots in C | https://www.pexels.com/photo/8691 |
| 0000213 | Pasta With Sauce in the Plate | https://www.pexels.com/photo/14737 |
| 0000234 | Grilled Meats | https://www.pexels.com/photo/236887 |
| 0000249 | Chicken Fingers | https://www.pexels.com/photo/60616 |
| 0000271 | Grilling Kebab | https://www.pexels.com/photo/53148 |
| 0000276 | Noodles With Vegetable in Bowl | https://www.pexels.com/photo/286283 |
| 0000280 | Close-up of Salad in Plate | https://www.pexels.com/photo/257816 |
| 0000281 | Close-up of Pizza | https://www.pexels.com/photo/315755 |
| 0000284 | Breakfast Sandwich on a biscuit | https://www.pexels.com/photo/139746 |
| 0000290 | Barbecues in Charcoal Grill | https://www.pexels.com/photo/533325 |
| 0000292 | Bacon & Rosemart | https://www.pexels.com/photo/192933 |
| 0000294 | Free stock photo of catsup, fast food, food | https://www.pexels.com/photo/115740 |
| 0000317 | Close-up of Salad in Bowl | https://www.pexels.com/photo/248509 |
| 0000320 | Wine Poured in Long-stem Glass | https://www.pexels.com/photo/290316 |
| 0000335 | Waffles with Fruit and Orange Juice | https://www.pexels.com/photo/374092 |
| 0000346 | Cheese Burger | https://www.pexels.com/photo/161675 |
| 0000353 | Free stock photo of baking, butter, candy | https://www.pexels.com/photo/134575 |
| 0000360 | Tofu Pad Thai | https://www.pexels.com/photo/46247 |
| 0000383 | Soup Dish | https://www.pexels.com/photo/40814 |
| 0000387 | Person Holding Wine Bottle | https://www.pexels.com/photo/374073 |
| 0000393 | Free stock photo of antipasti, bread, food | https://www.pexels.com/photo/59524 |
| 0000406 | Brown Wooden Chopsticks on White Ceramic Bowl with Pork Cutl | https://www.pexels.com/photo/37352 |
| 0000415 | Hamburger | https://www.pexels.com/photo/161674 |
| 0000425 | Free stock photo of bakery, breakfast, bun | https://www.pexels.com/photo/41298 |
| 0000433 | Spring Rolls on Glass Plate | https://www.pexels.com/photo/280018 |
| 0000434 | Selective Focus Photography of Grilled Slice of Meat and Tom | https://www.pexels.com/photo/262945 |
| 0000436 | Spaghetti Dish | https://www.pexels.com/photo/41320 |
| 0000440 | Shallow Focus Photo of Pasta | https://www.pexels.com/photo/546945 |
| 0000441 | Glass of Lemon Juice | https://www.pexels.com/photo/96620 |
| 0000457 | White Rice, Chicken and Broccoli on Black Non-stick Pan | https://www.pexels.com/photo/105588 |
| 0000470 | Fried Fruit on Plat E | https://www.pexels.com/photo/236780 |
| 0000472 | Green Tea | https://www.pexels.com/photo/230477 |
| 0000473 | Doner Kebab with Fries | https://www.pexels.com/photo/248468 |
| 0000476 | Pepperoni Pizza on Plate | https://www.pexels.com/photo/263041 |
| 0000478 | Pasta penne with tomato and rucola | https://www.pexels.com/photo/6461 |
| 0000507 | Hamburger on Table | https://www.pexels.com/photo/460599 |
| 0000528 | Free stock photo of agriculture, broccoli, close -up | https://www.pexels.com/photo/399629 |
| 0000529 | White Rice on Green Round Bowl | https://www.pexels.com/photo/47546 |
| 0000531 | Sliced Cake on Plate | https://www.pexels.com/photo/373066 |
| 0000532 | Flat-lay Photography of Person Holding Round White Bowl | https://www.pexels.com/photo/302544 |
| 0000556 | Deep Fried Dumplings Dish | https://www.pexels.com/photo/357809 |
| 0000565 | Burger on Brown Surface | https://www.pexels.com/photo/552056 |
| 0000575 | Two Bacon Burgers on Plates | https://www.pexels.com/photo/461382 |
| 0000576 | Steel Knife on Chopping Board | https://www.pexels.com/photo/162850 |
| 0000581 | Free stock photo of asian food, chopsticks, dinner | https://www.pexels.com/photo/80841 |
| 0000593 | Vegetable Rice Bowl | https://www.pexels.com/photo/76571 |
| 0000597 | Sushi and Fried Fish | https://www.pexels.com/photo/9210 |
| 0000601 | Selective Focus Photography of Fried Rice in Bowl | https://www.pexels.com/photo/343871 |
| 0000619 | Onion Rings Roasted Meat Burger | https://www.pexels.com/photo/47320 |
| 0000629 | Free stock photo of dish, food, lunch | https://www.pexels.com/photo/98874 |
| 0000662 | Bacon Sandwich | https://www.pexels.com/photo/166676 |
| 0000675 | Inside-Out Maki Sushi | https://www.pexels.com/photo/327172 |
| 0000694 | Person Holding a Chopsticks and Picking a Noodles in Black B | https://www.pexels.com/photo/74153 |
| 0000704 | Pancake With Maple Syrup | https://www.pexels.com/photo/397913 |
| 0000743 | Free stock photo of cheese, dish, food | https://www.pexels.com/photo/58722 |
| 0000745 | Eating salad | https://www.pexels.com/photo/6086 |
| 0000749 | White Ceramic Bowl and Plate | https://www.pexels.com/photo/213939 |
| 0000767 | Burrito | https://www.pexels.com/photo/580611 |
| 0000774 | Steak With Red Sauce on Late | https://www.pexels.com/photo/221149 |
| 0000781 | Fried Spring Rolls and Dumplings | https://www.pexels.com/photo/218769 |
| 0000782 | Waffle Beside Cherry and Ice Cream | https://www.pexels.com/photo/221092 |
| 0000784 | Brown and Red Pepperoni Pizza | https://www.pexels.com/photo/166451 |
| 0000806 | Green Tea | https://www.pexels.com/photo/229493 |
| 0000823 | Free stock photo of bread, breakfast, close -up | https://www.pexels.com/photo/96619 |
| 0000836 | Grilled Meat during Daytime | https://www.pexels.com/photo/55808 |
| 0000837 | Red Ceramic Mug on Gray Wooden Surface | https://www.pexels.com/photo/261568 |
| 0000861 | Pepperoni Pizza | https://www.pexels.com/photo/280453 |
| 0000864 | Grilled Sausages | https://www.pexels.com/photo/6026 |
| 0000876 | Pancakes | https://www.pexels.com/photo/76172 |
| 0000902 | Lunch | https://www.pexels.com/photo/5944 |
| 0000945 | Steak with Potato Dumplings and Fresh Tomatoes | https://www.pexels.com/photo/3660 |
| 0000946 | Currywurst with Fries | https://www.pexels.com/photo/263104 |
| 0000968 | Fried Chicken Sandwich | https://www.pexels.com/photo/214162 |
| 0001071 | Greek Baklava | https://www.pexels.com/photo/236851 |
| 0001145 | Blue Ceramic Coffee Mug on Saucer | https://www.pexels.com/photo/459306 |
| 0001177 | Mini Pizza Bagels | https://www.pexels.com/photo/263116 |
| 0001282 | Olive oil and Garlic on Bread | https://www.pexels.com/photo/301539 |
| 0001370 | Bavarian Soft Pretzel Sticks | https://www.pexels.com/photo/162996 |
| 0001381 | Red Pepper and Feta Salad | https://www.pexels.com/photo/9405 |
| 0001433 | Garlic Herb Roasted Olives | https://www.pexels.com/photo/5931 |
| 0001592 | Hot dog and sweet potato fries | https://www.pexels.com/photo/262892 |
| 0001635 | Baked Breads in Brown Wicker Basket | https://www.pexels.com/photo/33050 |
| 0001758 | Cooked Rice and Curry Food Served on White Plate | https://www.pexels.com/photo/674574 |
| 0001762 | Fruit Smoothie | https://www.pexels.com/photo/674689 |
| 0001777 | Person Holding Chopsticks and White Ceramic Bowl | https://www.pexels.com/photo/674576 |
| 0001809 | White Pizza with mushrooms, bacon, garlic | https://www.pexels.com/photo/2249 |
| 0001830 | BBQ Beef Burger with Bacon and Cheese and Waffle Fries | https://www.pexels.com/photo/660282 |
| 0001843 | Salmon sashimi | https://www.pexels.com/photo/629093 |
| 0001886 | Pork and Vegetable Grilled Kebabs | https://www.pexels.com/photo/604660 |
| 0001916 | Sparkling Wine | https://www.pexels.com/photo/268699 |
| 0001940 | Food With Broth on Black Pot | https://www.pexels.com/photo/75117 |
| 0001955 | Red Vegetable Fruit Juice | https://www.pexels.com/photo/236416 |

## What staging can't do yet

- **Photo uploads** answer 503 until an S3-compatible bucket and its keys are set
  (picture-storage.md).
- **Delivery orders and address lookups** answer 503 unless `GOOGLE_MAPS_SERVER_KEY` is set;
  pickup orders don't need it.
- **Printing** is paused, so accepted orders print nothing.
