# Feature Specification: Data lifecycle and retention

**Feature Branch**: `021-data-lifecycle` (backwards spec; built before Spec Kit)

**Created**: 2026-12-16

**Status**: Implemented

**Input**: [controller-decisions.md](../../docs/privacy/controller-decisions.md) (C10) and [retention-cleanup.md](../../docs/security/retention-cleanup.md). Describes the behaviour on `main` on 2026-12-16.

**Code**: `apps/api/src/main/kotlin/org/openclub/api/database/RetentionCleanup.kt`, `apps/api/src/main/kotlin/org/openclub/api/auth/AuthRecordCleanup.kt`

## User Scenarios & Testing *(mandatory)*

### User Story 1 - Records expire as the controller decided (Priority: P1)

An hourly job deletes what the club no longer needs: audit events after 12 months, archived members 24 months after
archiving, events after 24 months (10 years with recorded attendance), and the other records as decided.

**Why this priority**: required by the privacy notice for real data.

**Independent Test**: insert old records and run one batch.

**Acceptance Scenarios**:

1. **Given** audit events, **When** they are 12 months old, **Then** they are deleted in bounded batches. Test: `apps/api/src/test/kotlin/org/openclub/api/database/RetentionCleanupTest.kt::auditEventsAreDeletedAfterTwelveMonthsInBoundedBatches`
2. **Given** archived members, **When** 24 months passed, **Then** they are erased with an audit event. Test: `apps/api/src/test/kotlin/org/openclub/api/database/RetentionCleanupTest.kt::archivedMembersAreErasedTwentyFourMonthsAfterArchivingWithAnAuditEvent`
3. **Given** club records, **When** their periods end, **Then** they expire as the controller decided. Test: `apps/api/src/test/kotlin/org/openclub/api/database/RetentionCleanupTest.kt::clubRecordsExpireAsTheControllerDecided`, `apps/api/src/test/kotlin/org/openclub/api/teams/RideHttpTest.kt::aRideRequestEndsWithTheTeamAndTheEventAndIsExported`
4. **Given** events with recorded attendance, **When** 24 months passed, **Then** they stay 10 years, their squads still go, and an erased member's attendance goes. Test: `apps/api/src/test/kotlin/org/openclub/api/database/RetentionCleanupTest.kt::recordedAttendanceKeepsItsEventForTenYears`, `apps/api/src/test/kotlin/org/openclub/api/database/RetentionCleanupTest.kt::anErasedMembersAttendanceGoesAndThenItsEvent`
5. **Given** old accounts without a member and ended invitations, **When** they expire, **Then** they go with their identities and sessions, locked rows are skipped. Test: `apps/api/src/test/kotlin/org/openclub/api/database/RetentionCleanupTest.kt::onlyOldAccountsWithoutAMemberAreDeletedWithTheirIdentitiesAndSessions`, `apps/api/src/test/kotlin/org/openclub/api/database/RetentionCleanupTest.kt::invitationRecordsGoThirtyDaysAfterTheyEnded`, `apps/api/src/test/kotlin/org/openclub/api/database/RetentionCleanupTest.kt::anAccountLockedByAnotherTransactionIsSkippedNotDeleted`
6. **Given** expired login records, **When** cleanup runs (every minute), **Then** only expired ones go, in limited batches (at most 10 a run). Test: `apps/api/src/test/kotlin/org/openclub/api/auth/AuthRecordCleanupTest.kt::deletesOnlyExpiredRecordsInLimitedBatches`
7. **Given** a deletion rule that fails, **When** the hourly job runs, **Then** every other rule still runs, and the failure is logged under the rule's name. Test: `apps/api/src/test/kotlin/org/openclub/api/database/RetentionCleanupTest.kt::aRuleThatFailsDoesNotStopTheOthers`
8. **Given** a club in any time zone, **When** ages, end dates and retention periods are computed, **Then** today is the club's day (`OPENCLUB_TIME_ZONE`), not the server's. Test: `apps/api/src/test/kotlin/org/openclub/api/database/ClubTimeZoneTest.kt::todayIsTheClubsDayInSqlAndInKotlin`, `apps/api/src/test/kotlin/org/openclub/api/database/ClubTimeZoneTest.kt::aBirthDateAndTheAdultAgeAreJudgedOnTheClubsDay`, `apps/api/src/test/kotlin/org/openclub/api/RouteFilesAreHttpOnlyTest.kt::noCodeAsksTheServerForToday`

## Requirements *(mandatory)*

### Functional Requirements

- **FR-001**: Retention periods are those in controller decision C10 and decision 111 for attendance answers, fees, announcements, events and recorded attendance, and those in the table of [retention-cleanup.md](../../docs/security/retention-cleanup.md) for the rest: audit events 12 months, archived members 24 months, accounts without a member 2 years after the last sign-in (decisions 7 and 14), ended invitations 30 days (counted from acceptance, revocation or expiry, whichever came first), unhandled join requests 60 days (addendum 26), rides, absences and shift volunteers 12 months (addenda 25, 24 and 20), and ride requests as soon as the event has ended (addendum 44). The job runs once an hour and deletes in bounded batches (each rule at most 10 batches of 100 rows a run), with no legal hold for the pilot (decision 128). → US1-1, US1-3, US1-4, US1-6, US1-5
- **FR-002**: Erasure of an archived member writes one identifier-only audit event. → US1-2
- **FR-003**: The rules run independently: one that fails never stops the others. → US1-7
- **FR-004**: The app's calendar days are the club's own, in SQL and in Kotlin; only the operator's audit command reads its date as UTC. → US1-8

### Key Entities

- **Retention job** (hourly, batched), **Audit event**.

## Success Criteria *(mandatory)*

- **SC-001**: Every acceptance scenario above names at least one passing test (checked by `dev/check-spec-tests.py`).
