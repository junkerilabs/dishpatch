# Listing the chat assistant connection

What Claude's and ChatGPT's directories and the MCP Registry ask for, and where we stand (KAN-402).
Checked on January 1, 2027 against a local server at `b3b3779e`, signing in as each app does and
calling all 20 tools. Nothing has been sent in. Read the rules again before sending: they change.

## The rules

| Asked by | Rule | Here |
| --- | --- | --- |
| Claude, ChatGPT | 401 without a token, pointing to the protected resource's description | Met |
| Claude, ChatGPT | `resource` is the exact address, and the first authorization server is ours | Met |
| Claude, ChatGPT | S256 proof keys, announced in the metadata | Met |
| Claude, ChatGPT | The app registers itself, with no secret | Met, for `claude.ai`, `claude.com` and both of ChatGPT's return addresses |
| ChatGPT | `iss` comes back with the code and equals the issuer | Met |
| Claude | A dead refresh token answers `invalid_grant`; each works once and comes with the next | Met |
| Claude | Registration and tokens answer within 10 seconds | Met locally, under 0.1 seconds |
| Claude | Every tool has a title and the read-only mark, and a name of 64 characters or fewer | Met, the longest has 30 |
| ChatGPT | `readOnlyHint`, `destructiveHint` and `openWorldHint` are all set | Met: true, false, false |
| Claude, ChatGPT | No catch-all tool, no orders to the assistant in a description | Met |
| Claude, ChatGPT | A wrong question gets a useful answer, not a bare error | Met |
| Claude, ChatGPT | Answers hold no more than asked, and no contact details | Met, `PrivateDetails` and its tests |
| Both | Names use the product's own name | Met since the tools are named `heyord_...` |
| ChatGPT | `readOnlyHint` is false for a tool that writes logs | To be explained when asked: a call changes nothing of the restaurant's, and we keep a record of it |
| Claude | A program described by a web address in place of registering (CIMD) | Not built. Optional, and advised once many people connect |
| Claude Code | `http://localhost` with any port | Only the port it registered with, and any port for `127.0.0.1` |

## Before sending it in

1. Set `PROGRAM_APPROVAL_PAGE` on the server people will reach, and turn the switch on for one
   restaurant ([how](../environments.md)).
2. One owner from outside the team uses it for two weeks. Write down what it couldn't answer, what
   was too long and any wrong figure.
3. A demo restaurant with orders, payouts and reviews, with an owner's account that needs no
   authenticator app. Both directories sign in to it.
4. Public pages: the [help page](../../help/chat-assistants.md), a privacy policy that names what the
   tools return and that calls are kept for 90 days, and a support contact.
5. An icon, one to five categories, a one-line text of 200 characters at most and a description of
   2,000 at most.
6. **Claude:** a paid Claude plan, then the developer portal. **ChatGPT:** the person or the business
   verified with OpenAI, then the plugin portal, with test questions and the answers expected.
7. **MCP Registry** (still a preview): put the real address in [`server.json`](server.json) and prove
   that the domain in its name is ours.

Accounts, the directories' terms and the sending itself are the owner of this project's to do.

## Sources

- <https://claude.com/docs/connectors/building/review-criteria>
- <https://claude.com/docs/connectors/building/submission>
- <https://claude.com/docs/connectors/building/authentication.md>
- <https://developers.openai.com/plugins/deploy/app-review>
- <https://developers.openai.com/plugins/app-guidelines>
- <https://developers.openai.com/apps-sdk/build/auth>
- <https://modelcontextprotocol.io/registry/remote-servers>
