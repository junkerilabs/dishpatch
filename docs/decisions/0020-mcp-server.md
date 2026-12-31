# 20. Serve chat assistants with Spring AI's MCP server, one set of read-only tools per module

- **Status:** Accepted
- **Date:** 2026-12-30
- **Story:** KAN-396

## Context

An owner should be able to ask a chat assistant about their own restaurant: how sales were, what is
sold out, when the next payout comes. Assistants reach outside data over the Model Context Protocol
(MCP). Its version of 2026-07-28 keeps no session; most assistants still speak 2025-11-25, which
opens with a handshake. The first version only reads: no tool may change or delete anything.

An owner or manager already lets a program in with OAuth (KAN-372), and its token is good for one
address, `<issuer>/mcp`.

## Options considered

| Option | For | Against |
| --- | --- | --- |
| Spring AI's MCP server starter for Spring MVC, on the official MCP Java SDK | Maintained by the Spring team for this Spring Boot version; reads tools from annotated methods, with their schemas; runs in the servlet stack and filters we have | One start serves one version of the protocol; brings Spring AI's model classes, which nothing here uses |
| The MCP Java SDK alone | Fewer classes | We would write the schemas, the argument binding and the Spring MVC transport ourselves |
| Our own JSON-RPC endpoint | No dependency | A protocol to follow by hand, in two versions |
| The community project `mcp-server-security` for the sign-in | Made for this | Before 1.0 and outside Spring's support, and Spring Security already does the same: bearer tokens, the protected resource's description (RFC 9728) and the pointer to it |

## Decision

`/mcp` is served by `spring-ai-starter-mcp-server-webmvc` 2.1.1 on MCP Java SDK 2.2.1 (the newest
releases on Maven Central on Dec 30, 2026), in the API process.

- **Both versions, one address.** The starter serves 2026-07-28. `McpServerConfiguration` adds the
  SDK's stateless server for the versions with a handshake and picks one by the
  `MCP-Protocol-Version` header. Neither keeps a session, so any instance answers any call. The
  second server can go once assistants stop asking for it.
- **A module keeps its own tools.** They are `@McpTool` methods of a `*Tools` class in the module's
  `api` package, beside its controllers, and call the same application service as the signed-in
  person. Their only new dependency is on the location module, which knows the locations by name,
  and no rule about who sees what is written twice.
- **What tools share** is in `shared/mcp`: who is asking (`ToolCaller`) and how a method is called
  (`ToolMethod`). `ToolMethod` stands in for Spring AI's own call because that one answers a failure
  with the exception's message, which can hold SQL. Every answer loses what no assistant may read
  (`PrivateDetails`), so a tool can't tell it by mistake.
- **Who is let in** is decided in `identity`, beside the rest of program access: only a program's
  token for this address, looked up again on each call. The restaurant comes from the token alone;
  no header or host is read. Row-level security holds underneath.
- **Every tool only reads** and says so (`readOnlyHint`). `McpToolRulesTest` fails the build for a
  tool that doesn't, or that lacks a title, a description or an output schema.

## Consequences

- `json-schema-validator` moves from the tests to the application: the SDK checks arguments and
  answers with it.
- A new tool is one method and its row in the tests. A tool that changes something would need a new
  permission for people to approve, and a new decision.
- The names of tools are a contract with assistants: renaming one breaks chats that know it.
- Reversing it means removing `shared/mcp`, the `*Tools` classes and one dependency. Nothing else
  depends on them.
