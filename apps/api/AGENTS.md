# Kotlin backend agent instructions

Read root `AGENTS.md` and ADR-0001 first.

- Kotlin + Ktor; PostgreSQL; **jOOQ is mandatory** for database access; use Flyway migrations.
- Use jOOQ's **plain-SQL API with `?` bind parameters**; feature code does not use generated classes (see the ADR-0001 2026-11-17 amendment). Never interpolate request input into SQL.
- Read JSON request bodies only through `receiveJsonObject` (`JsonRequestBodies.kt`): it enforces content type, the 4 KiB limit, an object body and the exact allowed key set. All violations map to 400. Keep its database-free tests in `JsonRequestBodiesTest`.
- Keep operator CLI input checks in functions that take the environment as a map (`bootstrapInput`, `recoveryInput`) so they are tested without a database.
- Use `members/ActorSql.kt` for the actor-authorization predicate (active member + current verified identity + capability) instead of copying it into new queries. For a stand-alone club-wide check (the 404-or-403 decision, or a share-locked up-front check in a transaction) use `ActorSql.holdsClubWide`. For team content the 404-or-403 decision is `ActorSql.seesEveryTeam` (club-wide `VIEW_TEAMS` or `MANAGE_TEAMS`); writes that need `MANAGE_TEAMS` pass only that to `holdsClubWide`.
- Background jobs never hold a database connection while waiting on the network: claim rows in a short transaction, send on `Dispatchers.IO`, record each result in its own short write (`MailWorker.claim`/`deliver`/`settle`). Log their warnings with `logWarning` (counts only), failures with `logFailure`.
- A route that only needs "log the failure, answer 503, let cancellation through" wraps its work in `call.unavailableOnFailure { … }` (`HttpAnswers.kt`) instead of its own `try/catch`; `readSession` and `guarded` already do. Routes with their own error mapping (for example `DataAccessException` → 409) keep their `catch`, but must still rethrow `CancellationException` first.
- Production and test Kotlin compile with warnings as errors (`build.gradle.kts`); fix a new warning rather than suppressing it. The same rules apply to test code as to production code.
- Do not introduce Hibernate/JPA or Exposed as an alternative persistence layer.
- Keep jOOQ code and generated database records out of public API DTOs.
- Binds are positional, so a wrong order compiles and may bind the wrong value. Every reusable SQL fragment (`people`, `allowed`, `requestable` …) says in its doc comment which binds it takes, in order ("Binds nothing" too); a query built from fragments passes the binds in the order the fragments appear. Every new query gets a test where a wrong or foreign ID is refused, so a swapped bind fails a test.
- Removing a team assignment deletes what belongs to it in one trigger function, `end_team_assignment()` (V47): answers, helper shifts, rides and seats, call-ups and ride requests for that team's events. A new per-member record of team events is added there, not in a new trigger.
- API tests check every response against `docs/contracts/openapi-v1.yaml` (`ContractCheck.kt`, test-only): an undocumented status or a body that does not match its schema fails the test class. Call `checkContract()` before `module(...)` in every new test application. Test classes run one after another against one database (`maxParallelForks = 1`).
- Prefer concrete services and data access classes; add abstractions only where they provide an actual boundary. First trace a feature end-to-end through HTTP, authentication/authorization, SQL, tests and OpenAPI before changing the structure.
- SQL/code generation must be reproducible from versioned schema migrations.
- When changing routes, migrations, authentication, environment variables or build/test commands, update the OpenAPI contract, relevant ADRs and developer/runbook docs **in the same PR**. Check [documentation maintenance](../../docs/contributing/documentation.md).
- Keep HTTP parsing, status/error mapping and response DTOs at the route boundary; keep business policy and protected mutations in database/service code. Reuse repeated HTTP plumbing when it reduces real drift, but preserve intentional, explicit SQL authorization. Never replace an atomic authorized update with a separate permission check followed by an unguarded write (TOCTOU). Validate requests, enforce authorization and club isolation server-side, and use explicit transactions where appropriate.
- For authentication, URL parsing and provider/container changes, follow the [security review checklist](../../docs/contributing/security-review.md); verify relevant failure cases and actual runtime behavior.
- jOOQ JDBC work is blocking: do not run it on an event-loop thread. Document the dispatcher/connection-pool approach before implementation.
- Test SQL and migrations against PostgreSQL, including singleton-club enforcement, accountless records, required member fields, and local authorization denial.
- The internal `MemberAccess` lookup accepts an installation-local account ID from **verified authentication**, never untrusted request input. It is not by itself an HTTP authorization guard. See `docs/security/club-membership-access.md`.
- For an approved stable contract, prefer a complete secured feature slice (database/service, API, UI if needed, denial/invalid-input/revocation tests and contract/docs) over backend-only increments. Add denial and failure coverage whenever an authorization boundary changes. Do not add service/facade/repository layers, policy registries or generic frameworks solely for ceremony.
- Keep Kotlin formatting, static analysis and tests part of the normal PR checks once the backend is scaffolded.


**Package boundaries:** `auth` (OIDC/sessions), `database` (pool and Flyway), `members` (local member access), `club` (installation club endpoint), and root application wiring. Keep files focused; do not recreate one giant Kotlin package or add abstraction layers without need.
