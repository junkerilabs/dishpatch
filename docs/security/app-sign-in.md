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

## What the app has to do

- Keep the refresh token in the Keychain or Keystore, never in plain storage or a log.
- Store the new refresh token before using the new access token. The old one works for ten more
  seconds; after that it ends the session.
- Send one refresh at a time.
- Ask the person to sign in again on 401 `INVALID_REFRESH_TOKEN`. That is also what follows after they
  change their password or turn on an authenticator app from the app itself.
- Find the restaurant with `GET /api/v1/restaurant-lookup?address=`, and send the answer's `tenant` in
  `X-Tenant` from then on.
