# Feature Specification: Coach team page

**Feature Branch**: `006-coach-team-page` (backwards spec; built before Spec Kit)

**Created**: 2026-12-16

**Status**: Implemented

**Input**: [features.md](../../docs/features.md), *Coaches*. Describes the behaviour on `main` on 2026-12-16.

**Code**: `apps/api/src/main/kotlin/org/openclub/api/teams/EventAttendance.kt`, `apps/web/src/{CoachPages,TeamPage,AttendanceStatistics}.tsx`, `apps/web/src/coach.ts`, `apps/api/src/main/kotlin/org/openclub/api/teams/{EventAnswerHttpRoutes,EventCoachRoutes,TeamRouteChecks,TeamRouteInputs}.kt`

## User Scenarios & Testing *(mandatory)*

### User Story 1 - The next two weeks at a glance (Priority: P1)

The *Team* page starts with the next two weeks of all the coach's teams and how many have not answered.

**Why this priority**: the coach's first question is who still has to answer.

**Independent Test**: open *Team* as a coach of two teams.

**Acceptance Scenarios**:

1. **Given** a coach of several teams, **When** they open *Team*, **Then** the events that have not ended and start within 14 days from now (a running event included) are merged, soonest first, at most 8. Test: `apps/web/src/coach.test.ts::merges teams into the next two weeks, soonest first and capped`
2. **Given** answer totals and a team size, **When** the page counts, **Then** it shows how many have not answered (a Maybe counts as an answer), never below zero. Test: `apps/web/src/coach.test.ts::counts who has not answered, never below zero`

---

### User Story 2 - Names by answer (Priority: P1)

Each event lists names by answer, open ones first; minors appear by first name and initial, absences without a reason.

**Why this priority**: coaches plan line-ups from it; the privacy limits are non-negotiable.

**Independent Test**: open an event with adults, minors and an absence.

**Acceptance Scenarios**:

1. **Given** an event, **When** the coach opens it, **Then** names are grouped by answer with the open ones first. Test: `apps/web/src/coach.test.ts::groups names by answer with the open ones first`
2. **Given** a minor in the team, **When** the team's viewers or managers list the event's answers, **Then** the minor appears by first name and surname initial only, an adult with the full name. Test: `apps/api/src/test/kotlin/org/openclub/api/teams/TeamEventHttpTest.kt::theAnswerListShowsAMinorByFirstNameAndInitialAndAnAdultInFull`
3. **Given** an absence, **When** it is entered and shown, **Then** it answers No where nobody answered, an explicit answer wins, there is no reason field, and its optional note shows next to the No. Test: `apps/api/src/test/kotlin/org/openclub/api/teams/AbsenceHttpTest.kt::membersAndGuardiansEnterAndDeleteAbsencesWithinTheRules`, `apps/api/src/test/kotlin/org/openclub/api/teams/AbsenceHttpTest.kt::anAbsenceAnswersNoWhereNobodyAnsweredAndAnExplicitAnswerWins`, `apps/api/src/test/kotlin/org/openclub/api/teams/AnswerNotesHttpTest.kt::anAbsenceNoteStandsNextToTheImpliedNo`

---

### User Story 3 - Attendance statistics (Priority: P2)

Team managers and viewers see attendance statistics for their team only, for up to a year.

**Why this priority**: shows commitment over a season.

**Independent Test**: read statistics as a viewer of one team and of another.

**Acceptance Scenarios**:

1. **Given** viewers and managers, **When** they read statistics, **Then** they see them for their team only. Only events that have started and are not cancelled count. Without dates, the range is the last 12 months up to the club's today; a range spans at most 366 days between its dates. Test: `apps/api/src/test/kotlin/org/openclub/api/teams/TeamEventHttpTest.kt::viewersAndManagersSeeAttendanceStatisticsForTheirTeamOnly`, `apps/web/src/events.test.ts::reads the range uncached and validates the shape`

## Requirements *(mandatory)*

### Functional Requirements

- **FR-001**: The *Team* page shows only to people with a team permission and starts with the next two weeks. → US1-1
- **FR-002**: Minors appear to other members as first name plus surname initial; absences have no reason field, only an optional note for the team's viewers and managers, which the member and a child's guardians also see (OpenAPI 1.39.0, decision 125). → US2-2, US2-3
- **FR-003**: Statistics are limited to the reader's teams and to at most 366 days between the two dates. → US3-1
- **FR-004**: Answers are grouped with the open ones first, and the number not answered never goes below zero. → US1-2, US2-1

### Key Entities

- **Team event**, **Answer**, **Absence**, **Attendance statistics** (per member and range).

## Success Criteria *(mandatory)*

- **SC-001**: Every acceptance scenario above names at least one passing test (checked by `dev/check-spec-tests.py`).
