# Retention cleanup (V13; owner-approved defaults of 2026-11-18, controller decisions of 2026-11-20)

The API runs `RetentionCleanup` once an hour while a PostgreSQL database is configured. Each run works in bounded batches (100 rows, at most 10 batches) so a backlog cannot monopolize the connection pool. Each rule runs on its own: one that fails is logged by name and does not stop the others. Values are the **owner's product decisions** ([ADR-0008](../decisions/0008-owner-decisions-2026-11-18.md), decisions 7 and 14; the account rule was set to 2 years of inactivity by the owner); the controller's approval is still required before real member data, and the periods are constants in the code until the controller changes them.

| Data | Rule | How |
| --- | --- | --- |
| `audit_events` | Deleted when older than **12 months** | Batch chosen in a MATERIALIZED CTE so the limit holds, rows locked with `SKIP LOCKED`. |
| `accounts` | Deleted when **no member is linked** and the last login is older than **2 years**; the account's identity bindings and sessions go with it (`ON DELETE CASCADE`) | `accounts.last_login_at` (V13) is set whenever a session is created. Existing accounts start at the migration time. |
| `members` (archived) | Erased **24 months** after archiving: the row is deleted (archiving already removed grants and team assignments) and a `MEMBER_ERASED` audit event is written in the same statement | Bounded batches, `SKIP LOCKED`. Erasing earlier on request is done by an `EDIT_MEMBERS` holder through the API (decision 123) or with the operator command in [single-club operations](../deployment/single-club.md#erasing-a-member-operator-only-permanent). There is **no legal-hold switch**, by the controller's decision for the pilot (ADR-0008 decision 128): data needed longer, for example in a dispute, must be exported before it is deleted. |

| `event_attendance` | Deleted **12 months** after the event ended | Controller decision C10 of 2026-11-20 ([ADR-0008 addendum 19](../decisions/0008-owner-decisions-2026-11-18.md)). Routine expiry of club records, not audited. |
| `team_events` | Deleted **24 months** after the event ended; any remaining answers go with it (`ON DELETE CASCADE`). An event with recorded actual attendance (`event_presence`) is deleted **10 years** after it ended, with that attendance | C10, decision 111 (2026-12-14), not audited. |
| `event_squads` with their `squad_members` | Go with the event; for an event kept longer for its attendance, deleted **24 months** after it ended | Decision 111, not audited. |
| `fee_periods` with their `member_fees` | Deleted **24 months** after the due date (cascade). The club's bookkeeping keeps what it needs for 10 years (Art. 958f OR) outside OpenClub, so export what you need first. | C10, not audited. |
| `announcements` | Deleted **6 months** after the show-until date | C10, not audited. |
| `join_requests` | Deleted **60 days** after they arrived, if not handled | ADR-0008 addendum 26, not audited (no member data). |
| `event_rides` with `ride_passengers` | Deleted **12 months** after the event ended | ADR-0008 addendum 25, not audited. |
| `ride_requests` | Deleted once the event has ended | ADR-0008 addendum 44 (OpenAPI 1.41.0), not audited. |
| `member_absences` | Deleted **12 months** after the last day | By analogy with attendance answers (ADR-0008 addendum 24), not audited. |
| `shift_volunteers` | Deleted **12 months** after the shift ended; shifts go with their event (after 24 months, or 10 years for an event kept for its attendance; a shift holds no names) | By analogy with attendance answers (ADR-0008 addendum 20), not audited. |

All the rules use the same pattern: a batch of at most 100 chosen in a `MATERIALIZED` CTE in date order and locked with `FOR UPDATE SKIP LOCKED`, so a row locked by a running change is left for the next run. Another batch runs while any rule filled its batch (at most 10 per run). `RetentionCleanupTest` covers each new rule just past and just inside its period.

The email outbox (OpenAPI 1.19.0) is cleaned by the mail worker, not this job: sent messages are deleted after 7 days, unsent ones after 2 days, given-up ones 30 days after giving up (OpenAPI 1.43.0, ADR-0008 addendum 47). A sent or skipped message loses its text at once; an invitation's text carries its one-time link (1.45.0).

Since 2026-12-03 invitation records (`member_invitations`: a hash of the secret, its times and the accounts that created and accepted it) are deleted, with the children an invitation names, 30 days after the invitation was accepted, revoked or expired; an open invitation is never touched. The audit events (`INVITATION_CREATED`, `INVITATION_ACCEPTED`, `INVITATION_REVOKED`) keep the history for their 12 months.

**Linked accounts are never deleted**, however old: `members.account_id` is `ON DELETE SET NULL`, so deleting a linked account would silently unlink a member. The job therefore locks its candidates in one statement and deletes them in a second statement with a fresh snapshot that re-checks for a linked member. An account locked by a linking or recovery transaction is skipped. Tests cover both rules, the batch limit, a linked old account, an account locked by another transaction and the cascade.

**Not done by this job:** database backups, application logs, expired sessions and login transactions (`AuthRecordCleanup`, every minute). Failures are logged without data and the job tries again at the next run.
