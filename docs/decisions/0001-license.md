# 1. License for the public repository

- **Status:** Accepted
- **Date:** 2026-12-17

## Context

The repository is public. Without a license, the code is visible but nobody else has the
legal right to use, copy or modify it. The options considered were:

| Option | Others may reuse the code | Patent grant | Obligations on others |
| --- | --- | --- | --- |
| No license (all rights reserved) | No | No | None |
| MIT | Yes, including commercially | No explicit grant | Keep the copyright and license notice |
| Apache 2.0 | Yes, including commercially | Yes | Keep notices, state changes to files |

## Decision

Use the MIT License.

## Consequences

- Anyone may use, modify and redistribute the code, including in commercial products,
  provided they keep the copyright notice.
- The license covers code only. It grants no rights to the product name, logos or any hosted
  service, and no rights to data.
- Because the code is public and reusable, nothing confidential belongs in the repository:
  no credentials, customer data, private keys or internal endpoints. Configuration that
  differs per environment is supplied through environment variables or secret stores.
- Third-party dependencies keep their own licenses. Before adding a dependency, check that
  its license is compatible with MIT distribution (permissive licenses such as Apache 2.0,
  BSD and MIT are; strong copyleft licenses such as GPL and AGPL need review).
