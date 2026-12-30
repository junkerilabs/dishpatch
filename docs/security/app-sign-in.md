# Signing in from an app

How a phone or tablet app signs a person in and keeps them signed in (KAN-364), and why the
browser's sign-in is no weaker for it. The endpoints are under `/api/v1/auth/app`.

## Two kinds of session

| | Browser | App |
| --- | --- | --- |
| Refresh token | in an HTTP-only, `SameSite=Strict` cookie | in the answer's body, kept in the device's secure storage |
| Forged requests | the CSRF token | nothing to forge: no cookie is read |
| Longest session | staff 7 days, customers 30 days | 90 days (`APP_ABSOLUTE_SESSION_TTL`) |
| Unused | 30 days | 30 days |

Everything else is shared: the password check and its lockout, the authenticator code, the bot check
after refused sign-ins, rotation at every refresh, the end of the whole session when a used token
comes back, and the checks that end a session at once when the person is disabled, changes their
password, gets another role or signs out everywhere.

## What keeps them apart

- An app's refresh token starts with `app.`, and the stored hash covers the prefix. Taking it off or
  putting it on gives an unknown token, so neither kind works in the other's place.
- The app endpoints refuse any request with an `Origin` or `Sec-Fetch-Site` header, which browsers
  add and a page's script can't remove. A script that got into a restaurant's website can therefore
  not have a refresh token handed to it. This protects people in browsers; it does not prove that a
  caller is our app, and nothing relies on that.
- Refused sign-ins count per address across both, so guessing passwords as an app meets the bot check
  after as many tries. The app shows the check from the restaurant's website in a web view.
- A passkey belongs to a website. An iPhone app answers with that website's origin, and an Android
  app with its own name, which counts only at the app's sign-in and only when it is in
  `PASSKEY_APP_ORIGINS`.

## Ordering without an account

A person can also order in the app as a guest, register, or ask for a new password (KAN-413). On the
website those requests need the CSRF token. In an app they don't:

- The check is skipped only for these requests: cart check, delivery check, order quote, placing an
  order, paying for a guest's order by its link, registering and asking for a password email.
- It is skipped only when the request has no `Cookie`, no `Origin` and no `Sec-Fetch-Site` header
  (`AppRequests`). The CSRF token protects a person whose browser adds their cookies to a request
  that another website made. A request without cookies carries nobody's session, so there is nothing
  to protect. A browser always names where a request comes from, so it still needs the token, also
  for a visitor with no cookies yet.
- Anyone can send such a request with a script, as they could before by asking for a token first. What
  limits them is unchanged: the rate limits, the bot check on registering and password emails and,
  when it is switched on, on guests' orders, and the idempotency key.

An order is recorded as `APP` by the same test, for guests and for signed-in customers. It says where
an order probably came from, for lists and reports. It is no proof, so don't hang a price or a
permission on it.

## What the app has to do

- Send no cookies, and keep none that an answer sets (`credentials: "omit"`). A request with a cookie
  needs its CSRF token.
- Keep the refresh token in the Keychain or Keystore, never in plain storage or a log.
- Store the new refresh token before using the new access token. The old one works for ten more
  seconds; after that it ends the session.
- Send one refresh at a time.
- Ask the person to sign in again on 401 `INVALID_REFRESH_TOKEN`. That is also what follows after they
  change their password or turn on an authenticator app from the app itself.
- Find the restaurant with `GET /api/v1/restaurant-lookup?address=`, and send the answer's `tenant` in
  `X-Tenant` from then on.
