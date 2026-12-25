# OpenClub operator guide

For the person who installs and runs the server of one club, not for club members (they read the
[guides](../guides/README.md)). This page is the map of everything an operator does; each step links to its detailed
runbook. **Real member data** is approved for the pilot club's production installation since 2026-12-14 (M2, [roadmap](../roadmap.md)); the demo and every test stay synthetic.

## What runs

| Part | What it does | Data |
| --- | --- | --- |
| `web` (nginx) | Serves the React app, the service worker `/sw.js` and proxies `/api/` | none |
| `api` (Kotlin/Ktor) | All business logic; migrates the database at start; background jobs every minute (email, push) and hourly (retention) | — |
| `postgres` (17) | The only data store; needs the contrib extension `btree_gist` (since V40) | everything |
| Identity provider | Keycloak or Rauthy (one per installation); members sign in there | sign-in accounts |
| `demo-https` (Caddy) | TLS and the public entry in the one-host demo | none |

**Members create their own sign-in** (owner decision 89, 2026-12-02): with Rauthy, registration is open when Rauthy
email is configured (`compose.rauthy-email.demo.yaml` sets `OPEN_USER_REG`; Rauthy emails the link that sets the
password); with Keycloak, turn on *User registration* and *Verify email* (with SMTP) in the realm. An account alone
grants nothing: the person sees the club only after accepting an invitation. Without email at the identity provider,
create accounts in its admin UI as before.

One installation serves exactly one club. The demo kit for one Infomaniak VPS is in
[infomaniak-demo.md](../deployment/infomaniak-demo.md); the general reference is
[single-club.md](../deployment/single-club.md).

## Configuration

Host names, the club name and the optional email and push settings live in the YAML settings file
(`/etc/openclub/demo.yaml`, template [`demo.example.yaml`](../../dev/deployment/demo.example.yaml)); scripts read it
instead of taking host names on the command line. Secrets live only in the private env file the scripts create
(`envDirectory`, default `/opt/openclub-demo-env/.env`, mode 600). Never commit either with real values.

The API reads these environment variables (all set by the compose files from the env file):

| Variable | Purpose |
| --- | --- |
| `DB_URL`, `DB_USER`, `DB_PASSWORD` | PostgreSQL connection |
| `OPENCLUB_AUTH_MODE` | `production` (HTTPS) or `development` (loopback); default `disabled` |
| `OPENCLUB_PUBLIC_ORIGIN` | The browser origin, for example `https://club.example.ch` |
| `OPENCLUB_OIDC_ISSUER`, `OPENCLUB_OIDC_AUTHORIZATION_ENDPOINT`, `OPENCLUB_OIDC_CLIENT_ID`, `OPENCLUB_OIDC_CLIENT_SECRET`, `OPENCLUB_OIDC_REDIRECT_URI` | Sign-in through the identity provider ([auth runtime](../security/auth-runtime.md)) |
| `OPENCLUB_SMTP_HOST`, `_PORT`, `_TLS`, `_USERNAME`, `_PASSWORD`, `_FROM` | Optional email notifications ([single-club, email](../deployment/single-club.md#email-notifications-optional)) |
| `OPENCLUB_TIME_ZONE` | The club's calendar day everywhere (ages, end dates, retention), times in emails and push, absence days, event days in bulk changes, presence lists and J+S exports, the helper season (default `Europe/Zurich`) |
| `OPENCLUB_PUSH_PUBLIC_KEY`, `OPENCLUB_PUSH_PRIVATE_KEY`, `OPENCLUB_PUSH_SUBJECT`, `OPENCLUB_PUSH_HOSTS` | Optional push notifications (below) |
| `PORT` | API port inside the container (default 8080) |

A partial or invalid email, push or sign-in configuration stops the API at startup instead of running half-configured.

## Installing the demo

Follow [infomaniak-demo.md](../deployment/infomaniak-demo.md): order the VPS, set DNS, write the settings file, run
`deploy-demo.sh`, optionally set up email for Rauthy and the app, bootstrap the first club and administrator, optionally load
fictional data, and record the evidence for the [M1 acceptance walkthrough](../deployment/m1-acceptance-walkthrough.md).

## Email and push

- **Email** goes through the club's own SMTP server; without `OPENCLUB_SMTP_HOST` it is off, and invitations are only
  shown as links to copy (with it, editors can send invitations by email, singly or to everyone without a sign-in). Messages wait in an
  outbox, are retried with growing waits for about 16 hours (8 attempts; a message that still fails is logged as
  given up, without its text, and shown to editors on *Waiting for you* for 30 days), and are deleted 7 days after sending (2 days if still pending, 30 days after being given up). The database refuses any
  statement running longer than 30 s and ends a transaction left idle for 60 s; migrations run without the limit.
- **Push** (optional, works with or without email): add `push.hosts` to the settings file, run
  `bash dev/deployment/configure-demo-push.sh --synthetic-only`, then restart the API. The script creates the VAPID key
  pair with the app's own `PushKeysCli` and prints no key; a rerun keeps the keys (new keys make every device subscribe
  again). Outside the demo kit, `./gradlew generatePushKeys` in `apps/api` prints a pair. Allow outbound HTTPS to the
  listed push hosts. The server only sends empty pushes; devices fetch only the subjects from the app, so the push services see
  no personal data. A `.suffix` in `push.hosts` needs at least three labels (`.push.apple.com`, not `.apple.com`); the
  API calls push services directly (no HTTP proxy) and only when the name resolves to public addresses. A device that
  fails for 10 messages in a row is removed and must turn push on again. Members turn push on per device under *Family* → *Email notifications*.

## Operator commands

All run against the same database as the API (`DB_URL`, `DB_USER`, `DB_PASSWORD`), never through the web. In the demo
they run inside the API container (`java -cp '/app/lib/*' <class>`), elsewhere through Gradle in `apps/api`.

| Task | Gradle task / class | Notes |
| --- | --- | --- |
| Create the club and first administrator | `bootstrapFirstClub` / `club.BootstrapCliKt` | Once; demo: `bootstrap-demo-club.sh` |
| Recover a lost sole administrator | `recoverSoleAdmin` | Only with the [recovery procedure](../security/admin-recovery-procedure.md) |
| Read the audit trail | `showAuditTrail` / `database.AuditTrailCliKt` | Identifiers only, read-only |
| Export one member's data | `exportMember` / `members.MemberExportCliKt` | For a verified access request |
| Erase an archived member | `eraseMember` / `members.MemberErasureCliKt` | Permanent; re-run after any restore |
| Create push keys | `generatePushKeys` / `notifications.PushKeysCliKt` | Prints two env lines |

Details and the confirmation variables of each command are in [single-club.md](../deployment/single-club.md).

## Automatic housekeeping

The API deletes on its own, in small batches: audit events after 12 months; sign-in accounts without a member after
2 years without sign-in; archived members 24 months after archiving; attendance answers, volunteer sign-ups, rides
and absences 12 months after the event or day; events (with their squads, attendance ticks and coach-message log)
24 months after they end, but an event with recorded attendance ticks 10 years after it ends, with its shifts and
coach-message log (no names), while its squad still goes after 24 months; fee periods 24 months after the due date; announcements 6 months after show-until; join
requests after 60 days. Expired sessions and unfinished sign-ins go every minute; the email outbox as described above.
An invitation is valid 7 days; its record (a hash of the secret, times and who created and accepted it) is deleted 30
days after it was accepted, revoked or expired. See [retention cleanup](../security/retention-cleanup.md). Nothing here replaces
a backup.

## Backups, upgrades and rollback

- **Backups:** the synthetic demo needs none by owner decision, but has an optional encrypted backup, check and
  restore onto a new server ([runbook, Backups](../deployment/infomaniak-demo.md#backups-optional)); a real-data
  installation needs encrypted off-host backups before M2. Rehearse restores with [backup-restore-rehearsal.md](../deployment/backup-restore-rehearsal.md).
- **Upgrades:** take and verify a backup, deploy the new images, check that the API started (it migrates forward
  only). Since V40 the database needs `btree_gist`; it is a trusted extension the database owner can create, so only a
  managed PostgreSQL where the app role does not own the database needs an administrator to run
  `CREATE EXTENSION btree_gist` once. See [upgrade-and-rollback.md](../deployment/upgrade-and-rollback.md).
- **Rollback** means restoring the pre-upgrade backup; migrations are not undone.
- **Open browser tabs after an upgrade:** each build writes `/version.json`. A tab still running the old app checks it
  when it comes back to the front (at most once a minute) and shows *A new version is available* with *Reload*. The
  page itself is never cached (`Cache-Control: no-cache`); the built files under `/assets/` carry a content hash and
  are cached for a year. The build ID is the checked-out commit (`demo-compose.sh` passes it as `OPENCLUB_BUILD_ID`), so
  rebuilding the same code does not ask anyone to reload; without it, the build time is used. The API reports the same
  commit at `/api/version` (empty without it), so you can see that both parts run the version you deployed.
- **Compression:** nginx compresses the app's own files (the JavaScript from about 540 kB to about 160 kB). API answers
  are not compressed on purpose: they carry the CSRF token, and compressing secrets next to text an attacker can choose
  is what BREACH-style attacks need (`gzip off` for /api/). This also holds behind a reverse proxy: Caddy adds a `Via`
  header, and nginx compresses such requests only with `gzip_proxied any` (until 2026-12-06 the hosted demo sent its
  JavaScript uncompressed because of that; the Compose smoke test now checks it with a `Via` header). Do not add
  `encode` to a Caddyfile in front: it would also compress the API. Fonts are files, never `data:` URLs (the CSP
  forbids them).

## Logs and privacy

- The API logs to standard error (`demo-compose.sh logs api`). Every request that ends in *unavailable* (503) and
  every failed background job (email, push, cleanup) writes one line `org.openclub.api.failures`: the method and the
  route with IDs shown as `{id}` and secrets as `{secret}`, *outage* (the database, the network or
  another service, which usually passes) or *unexpected error* (usually a defect to report), the exception classes, the SQL
  state and the OpenClub stack frames. Each reminder and each deletion rule is a step of its own, named in its line, so
  one that fails does not stop the others. Exception messages are never logged, because database messages can quote member data.
- Beyond that it logs no request paths, addresses, message texts or push endpoints.
- Calendar links carry a secret in the path: keep access logs off for `/api/v1/calendar/` on any extra proxy.
- The public join form trusts the last `X-Forwarded-For` entry: any extra proxy must replace it, not append.
- Never paste env files, member IDs or database dumps into issues, chats or CI output.

## Troubleshooting

| Symptom | Look at |
| --- | --- |
| *Unavailable* on a page | `demo-compose.sh logs api | grep failures`: the route, *outage* or *unexpected error*, the exception class and where in the code |
| API restarts at startup | `demo-compose.sh logs api`: an invalid email, push or OIDC setting is named in the error |
| Sign-in answers *unavailable*, the rest works | The identity provider was down when the API started; it recovers by itself once the provider answers (`logs api`: *Identity provider discovery*). If it does not, check the issuer address and its certificate |
| Sign-in fails | The identity provider's logs and the client secret (`fetch-demo-client-secret.sh`) |
| No emails | `OPENCLUB_SMTP_*`, the outbox failures counted in the API log |
| No push on a phone | `push.hosts` includes the vendor, outbound HTTPS allowed, the member turned push on for that device (iPhone: from the home-screen app) |
| Upgrade stops at migration V40 | `btree_gist` missing: create the extension as database owner |

More in the [demo troubleshooting](../deployment/infomaniak-demo.md#troubleshooting).
