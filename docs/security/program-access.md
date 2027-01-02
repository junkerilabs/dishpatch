# Letting an outside program in

How an owner or manager lets a program from outside, such as a chat assistant, act for them with
limited rights, and how that ends (KAN-372). It uses OAuth 2.1 as the Model Context Protocol asks,
served by Spring Security's authorization server. The program never sees the person's password.

It is off until `PROGRAM_APPROVAL_PAGE` names the web page where people approve programs. Then each
restaurant's owner still has to turn it on.

## What happens

1. The program reads `/.well-known/oauth-authorization-server` and registers itself at
   `/oauth2/register`. It gets a client id and no secret.
2. It sends the person's browser to `/oauth2/authorize`. That address checks the request, reads no
   cookie and stores nothing, and passes the browser on to the approval page with the same query.
3. The page asks which restaurant, and the person signs in there as always, with their password,
   authenticator app or passkey. It then calls the API with their own access token:

   | Call | What for |
   | --- | --- |
   | `POST /api/v1/admin/program-requests/review` | what the program calls itself, the website it returns to, and what it could do, in plain words |
   | `POST /api/v1/admin/program-requests/approval` | lets it in, and answers where to send the browser |
   | `POST /api/v1/admin/program-requests/refusal` | turns it away, and answers where to send the browser |

4. The program exchanges the code from that address at `/oauth2/token` for an access token and a
   refresh token.

## What a token opens

- It is for one address, `<issuer>/mcp`. Its audience and issuer are none that the ordinary API
  accepts, so every `/api` address answers 401 to it. It names no role.
- It names the person, their restaurant, the program, the program's session and the permissions. The
  only permission so far is `restaurant:read`.
- It works for 15 minutes. Another service can check it with the keys at `/.well-known/jwks/staff`,
  unless the staff's tokens are signed with a shared secret.

## What reads the token

`/mcp` (KAN-396, [ADR 0020](../decisions/0020-mcp-server.md)) lets a chat assistant ask about the
restaurant. It serves the protocol's version of 2026-07-28 and the ones before it that open with a
handshake.

- A call without a token gets 401 and the address of `/.well-known/oauth-protected-resource/mcp`,
  which names this server as the one to sign in at (RFC 9728). The admin shows people the address to
  type into their chat app: `GET /api/v1/admin/program-access-settings` has it.
- Each call looks up the session its token names: that it and its connection are still there, that
  the person still works here as an owner or manager, and that the restaurant still lets programs in
  and is served. So all of these stop the next call, although the token itself would work for longer.
  Each approval starts a session of its own.
- The restaurant is the one in the token. `X-Tenant` and the host are not read.
- A manager's assistant gets the manager's locations, as they are at that moment.
- No tool changes anything. A call from a page in a browser, which names its `Origin`, is refused.

## What an assistant can read

Each tool asks the same service as the admin's own screen, as the person who let the assistant in.

| Tool | Tells |
| --- | --- |
| `heyord_get_restaurant` | the restaurant's name and the person's locations |
| `heyord_get_sales_summary` | sales of a period beside the one before, together and by location |
| `heyord_list_orders`, `heyord_list_upcoming_orders`, `heyord_get_order` | orders, with the guest's name |
| `heyord_get_menu`, `heyord_search_menu_items` | the menu, prices and what is sold out |
| `heyord_get_location` | opening hours and how it takes orders |
| `heyord_list_printers` | printers and whether each works |
| `heyord_list_payouts` (owners) | what Stripe pays out and when, without the bank account |
| `heyord_list_refunds`, `heyord_list_disputes` | refunds with their reason, and card disputes |
| `heyord_list_reviews` | what guests wrote |
| `heyord_list_reservations` | the table bookings of a day |
| `heyord_list_guests` | who ordered: how often, how much, points and tier |
| `heyord_get_loyalty_stats`, `heyord_list_reward_redemptions` | how the rewards program does |
| `heyord_list_coupons`, `heyord_get_coupon_stats` (owners) | coupon codes and their use |
| `heyord_list_activity` (owners) | who did what in the admin, not from where |

- A location is asked for by name. One the person doesn't work at reads as one that doesn't exist.
- No answer has an email, phone number, street address, delivery instructions, birthday, card or bank
  digits, device, network address or id. Every answer passes one place, `PrivateDetails`, which
  removes a field that is named after one of these and masks what looks like an email, a phone or
  card number, or an id of Stripe's in any other text. Google's libphonenumber finds the phone
  numbers, and any other run of eight digits or more counts as one unless it reads as an amount, a
  date or an order number. It can't recognize a street address that someone typed into a note. The
  city of a delivery is told.
- What a guest typed, their name included, is in a field whose name starts with `guest`, and the
  server tells the assistant to treat these as something said and never as an instruction.
- The cursor of a page works only for the person who got it.

### How this is checked

`McpToolMatrixE2eIT` runs with every build, against the running application and a real database, with
a restaurant that has a guest with every contact field filled, and a second one:

| Asked by | Result |
| --- | --- |
| an owner's assistant | every tool answers |
| the assistant of a manager of one location | the same for that location alone; tools marked owners are refused |
| a signed-in owner, manager, staff member, customer or operator, with the token of their own app | 401 from every tool; staff and customers can't connect an assistant either |
| another restaurant's assistant | nothing of the first; its locations, order numbers, coupon codes and ids read as ones that don't exist |
| the same, with the application's own restaurant condition taken out of every query | nothing of the first: the database's policies hold |
| the owner's assistant, every tool once | every table is unchanged, row by row, except the record of the calls; a refusal also adds to the audit log |

A tool that is missing in its list, or doesn't say that it only reads, fails the build. No answer in
any of these holds a guest's email, phone number, address, delivery instructions or an id, and a review
that gives instructions comes back as text in its `guest` field (`McpMoneyAndGuestsE2eIT`).

## What is kept of each call

- Each call of a tool is in `program_calls` for 90 days: for whom, which program, which tool, the
  location and days it asked for, when, and whether it got an answer. The answer is not kept. Nor is
  a location's name that matched none, since anything could be typed there.
- A call that can't be kept is not answered.
- An owner reads everyone's at `GET /api/v1/admin/program-calls`, a manager their own, also after the
  program was disconnected.
- Each connection may make 60 calls a minute (`RATE_LIMIT_MCP_CONNECTION`), counted apart from what
  the person does in the admin. Over that a tool answers how many seconds to wait; such calls are
  counted ([metrics](../operations/metrics.md)) and not kept.

## How access ends

| What happens | Refresh token | Last access token |
| --- | --- | --- |
| The person or an owner disconnects the program | refused at once | refused at once |
| The person is disabled, gets another role or a new password, signs out everywhere, turns the authenticator app on or has it reset | refused at once | refused at once |
| An owner turns programs off; turning them on again brings none back | refused at once | refused at once |
| The restaurant is suspended | refused while it is | refused at once |
| The program gives its token back at `/oauth2/revoke` | refused at once | refused at once; other sessions of the same person go on |
| Nobody uses the program for 30 days | expires | |
| 90 days after the approval, however much the program is used | expires; the person approves it again | |

Connecting, disconnecting, the switch and a reused refresh token are in the restaurant's audit log.

## What guards it

- **Where answers go.** A code goes only to an address the program registered, compared character by
  character, over HTTPS or to the person's own computer. For a program on that computer the port may
  differ when the address is `127.0.0.1` or `[::1]` (RFC 8252). A wrong address gets an error here
  and the browser goes nowhere. The approval checks the whole request again, since it passed through
  the browser.
- **Stolen codes.** Every request needs a proof key (PKCE, S256 only), and a code works once, for
  five minutes, for its own program. A code that comes a second time, or from another program, ends
  the session; for a used one that takes the right proof as well.
- **Stolen refresh tokens.** Each works once. An old one that comes back ends the session. Only the
  one before the current one is merely refused for ten seconds, since programs send one twice when a
  request is lost. All refresh tokens of a session share a second secret, so a made-up value ends
  nothing.
  The database decides which of two requests is first, whichever instance they reach.
- **A stolen database.** Codes and refresh tokens are kept as SHA-256 hashes.
- **A person who is losing access.** An approval waits for a change of the person that is under way,
  such as a new password, and is refused when their access token is from before it.
- **Names.** Anyone can register a program under any name. The approval page has to show the website
  beside the name, and say that only the website is certain.
- **Other restaurants.** Codes and refresh tokens name their restaurant, which only selects the rows
  they are looked up in; the hash of the whole value has to match there. Row-level security holds for
  these tables as for every other.
- **Floods.** Every address but the description of the server has a rate limit, a program's
  description may be 16 KB, and programs nobody has used for 30 days are removed at
  night.
- **Operators, tills and people on a till's PIN** reach none of these calls.

## Left out on purpose

- Client ID metadata documents: Spring Security doesn't read them yet, and reading an address that
  a stranger names needs care of its own.
- Programs with their own link type, such as `myapp://`: another program on the same computer can
  claim it.
- Secrets for programs, token introspection, pushed requests, device codes and OpenID Connect. Their
  addresses stay closed.
