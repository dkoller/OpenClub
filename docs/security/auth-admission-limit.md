# R05: Authentication admission budget

Login and callback are unauthenticated entry points. A process-local, fixed-memory
one-minute budget admits up to 600 login requests, 1200 callback requests and 600 invitation
acceptances per API instance (a high backstop; before 2026-12-07 it was 60, 120 and 60). Exhausted budgets return HTTP 429 with `Retry-After: 60` and
`Cache-Control: no-store` before DB/token work. The response is
`application/json` with `{"code":"rate_limited","message":"Authentication rate limited"}`
per the [authentication API contract](../contracts/auth-api-proposal.yaml). Callback rejection still
clears the pre-authentication binding cookie.

This is intentionally a small, static safety bound. It does not trust
`X-Forwarded-For`, store unbounded IP keys, or install a rate-limiter framework.
It is **not** per-client fairness, shared across replicas, or a substitute for
reverse-proxy/edge DDoS controls. An attacker can exhaust the shared budget and
temporarily deny legitimate login. Review/adjust deployment edge controls before
public exposure. Already-issued sessions and `/auth/me` are unaffected.

The OpenAPI login/callback 429 responses document this body and the
`Retry-After` header; admission limiting is implemented rather than proposed.

**Per-address limit (2026-12-07):** because the shared budget alone lets one script lock everyone out, `apps/web/nginx.conf`
limits `/api/v1/auth/login`, `/api/v1/auth/callback`, `/api/v1/invitations/accept`, `/api/v1/public/join-requests` and `/api/v1/public/members` to
30 requests a minute per address (burst 20, then HTTP 429). The visitor's address comes from `X-Forwarded-For` only when
the peer is on a private range (the Caddy of the hosted demo); a deployment with another proxy in front must keep
that proxy's range private or add its own limit. Calendar feed links are not limited: calendar services fetch from
addresses shared by many users.

Run `./gradlew test --tests '*AuthAdmissionLimiterTest'` in `apps/api`.
