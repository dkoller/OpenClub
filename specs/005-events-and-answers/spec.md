# Feature Specification: Trainings, events and answers

**Feature Branch**: `005-events-and-answers` (backwards spec; built before Spec Kit)

**Created**: 2026-12-16

**Status**: Implemented

**Input**: [features.md](../../docs/features.md), *Trainings and events*. Describes the behaviour on `main` on 2026-12-16.

**Code**: `apps/api/src/main/kotlin/org/openclub/api/teams/{TeamEvents,TeamEventHttpRoutes,TeamEventRouteBodies,TeamRouteChecks,TeamRouteInputs,EventAttendance,EventAnswerHttpRoutes,EventCoachRoutes}.kt`, `apps/web/src/{SchedulePage,StartPage,EventPage,EventBits,TeamSchedule}.tsx`, `apps/web/src/{events,schedule,useMyEvents}.ts`

## User Scenarios & Testing *(mandatory)*

### User Story 1 - Team managers plan events (Priority: P1)

Team managers plan trainings, matches and other events, also weekly or every two to four weeks; they cancel or delete
single dates.

**Why this priority**: the schedule is the club's core daily task.

**Independent Test**: create a weekly training, cancel one date, delete another.

**Acceptance Scenarios**:

1. **Given** a team manager, **When** they create, edit, cancel and delete events, **Then** only their teams' events change. Test: `apps/api/src/test/kotlin/org/openclub/api/teams/TeamEventHttpTest.kt::managersCreateEditCancelAndDeleteOnlyTheirTeamsEvents`, `apps/web/src/events.test.ts::writes events with CSRF, trimmed optional text and the repeat zone`
2. **Given** a weekly training, **When** it crosses a daylight-saving change, **Then** it keeps its local time. Test: `apps/api/src/test/kotlin/org/openclub/api/teams/TeamEventsWeeklyTest.kt::aWeeklyTrainingKeepsItsLocalTimeAcrossDaylightSaving`
3. **Given** a repeat every one to four weeks, **When** it is created, **Then** copies run up to the end date, only with a repeat, and every copy keeps the deadline before its own start. Test: `apps/api/src/test/kotlin/org/openclub/api/teams/TeamEventsWeeklyTest.kt::everyTwoWeeksUpToTheEndDate`, `apps/api/src/test/kotlin/org/openclub/api/teams/AnswerNotesHttpTest.kt::repeatsEveryOneToFourWeeksOnlyWithARepeat`, `apps/api/src/test/kotlin/org/openclub/api/teams/AnswerNotesHttpTest.kt::weeklyCopiesKeepTheSameDeadlineBeforeTheirStart`, `apps/web/src/events.test.ts::lists every copy of a series, every one to four weeks, as the server creates them`
4. **Given** a weekly training in the browser, **When** it is created and answered, **Then** answers, a shift, rides, reminders and statistics work on it. Test: `dev/auth-e2e/club-e-teams-events.spec.js::a weekly training, its answers, a shift, rides, reminders and statistics`

---

### User Story 2 - Members see their schedule (Priority: P1)

Every member sees their teams' and their children's events on *Start* (what still needs an answer) and *Schedule*
(by week, filtered per child).

**Why this priority**: "Is Lea coming Saturday?" is the most frequent question.

**Independent Test**: sign in as a parent of two children and filter the schedule.

**Acceptance Scenarios**:

1. **Given** members, guardians and viewers, **When** they read schedules, **Then** each sees exactly the schedules they may. Test: `apps/api/src/test/kotlin/org/openclub/api/teams/TeamEventHttpTest.kt::eachPersonSeesExactlyTheSchedulesTheyMay`, `apps/web/src/events.test.ts::reads my events strictly`
2. **Given** *Start*, **When** it lists open answers, **Then** only answers that are missing and still possible appear. Test: `apps/web/src/schedule.test.ts::lists only answers that are missing and still possible`
3. **Given** a family, **When** the schedule is shown, **Then** the member comes first, then the children by name, and it filters to one person. Test: `apps/web/src/schedule.test.ts::puts the member first, then children by name`, `apps/web/src/schedule.test.ts::filters events and answer rows to one person`
4. **Given** events over several weeks, **When** they are listed, **Then** they are grouped by the week they start in, Monday first. Test: `apps/web/src/schedule.test.ts::groups by the week an event starts in (Monday first) and keeps the next week`
5. **Given** one event, **When** it is opened from *My schedule*, **Then** it shows only if it is the caller's. Test: `apps/api/src/test/kotlin/org/openclub/api/teams/AnswerNotesHttpTest.kt::oneEventOfMySchedule`, `apps/web/src/events.test.ts::reads one event of My schedule, null when it is not the caller’s`

---

### User Story 3 - Answer Yes, No or Maybe (Priority: P1)

Members answer for themselves or their child until the start, with an optional note, or *Yes to all* for the open
trainings; the team's coaches see who comes, everyone sees the totals.

**Why this priority**: the answer is what coaches plan with.

**Independent Test**: answer for a child, change it, try after the start.

**Acceptance Scenarios**:

1. **Given** members and guardians, **When** they answer until the start, **Then** it is saved and team viewers see the answers. Test: `apps/api/src/test/kotlin/org/openclub/api/teams/TeamEventHttpTest.kt::membersAndGuardiansAnswerUntilTheStartAndTeamViewersSeeTheAnswers`, `apps/web/src/events.test.ts::answers, clears and lists attendance`
2. **Given** an event that started (also while it is still running), was cancelled or is past its answer deadline, **When** someone answers, **Then** it is refused; a deadline lies at most 60 days before the start. Test: `apps/api/src/test/kotlin/org/openclub/api/teams/AnswerNotesHttpTest.kt::nobodyAnswersAfterTheDeadline`, `apps/api/src/test/kotlin/org/openclub/api/teams/TeamEventHttpTest.kt::membersAndGuardiansAnswerUntilTheStartAndTeamViewersSeeTheAnswers`, `apps/web/src/events.test.ts::closes answers at the start and for cancelled events`
3. **Given** an answer with a note, **When** it is saved, **Then** in the app only the team's viewers and managers, the member and, for a child, each of its guardians see the note, whoever wrote it, and it is part of the member's export (decision 125). Test: `apps/api/src/test/kotlin/org/openclub/api/teams/AnswerNotesHttpTest.kt::bothGuardiansReadTheNotesAboutTheirChildAndNoOtherMemberDoes`, `apps/api/src/test/kotlin/org/openclub/api/teams/AnswerNotesHttpTest.kt::aNoteGoesWithTheAnswerAndOnlyCoachesAndTheAuthorSeeIt`, `apps/api/src/test/kotlin/org/openclub/api/teams/AnswerNotesHttpTest.kt::notesAreInTheMemberExport`
4. **Given** open trainings, **When** a member taps *Yes to all*, **Then** only open events without an answer are filled (started, cancelled and past-deadline events are skipped), grouped per person and team. The app always sends Yes; the API takes Yes, No or Maybe for up to 60 events per request. Test: `apps/api/src/test/kotlin/org/openclub/api/teams/AnswerAllHttpTest.kt::yesToAllFillsOnlyOpenEventsWithoutAnAnswer`, `apps/web/src/schedule.test.ts::groups open trainings without an answer by person and team, two or more only`, `apps/web/src/events.test.ts::posts one answer for the listed events with the CSRF token`

### Edge Cases

- An odd answer value or a malformed *Yes to all* (including more than 60 events) is refused. Test: `apps/api/src/test/kotlin/org/openclub/api/teams/AnswerAllHttpTest.kt::aMalformedRequestIsRefused`
- Repeat bounds are enforced: at most 52 copies. Test: `apps/api/src/test/kotlin/org/openclub/api/teams/TeamEventsWeeklyTest.kt::boundsAreEnforced`
- *Yes to all* groups hold at most 60 open trainings each. Test: `apps/web/src/schedule.test.ts::lists at most 60 per group`
- An event lasts at most 7 x 24 hours, also across a clock change. Test: `apps/api/src/test/kotlin/org/openclub/api/database/ClubTimeZoneTest.kt::aWeekLongEventMayCrossTheClockChange`, `apps/api/src/test/kotlin/org/openclub/api/teams/TeamEventHttpTest.kt::managersCreateEditCancelAndDeleteOnlyTheirTeamsEvents`

## Requirements *(mandatory)*

### Functional Requirements

- **FR-001**: Only a team's managers create, change, cancel or delete its events; an event lasts at most 7 x 24 hours. → US1-1, EC-4
- **FR-002**: Members answer for themselves and guardians for their children, until the event starts or, when one is set, until its answer deadline (at most 60 days before the start); cancelled events take no answers. → US3-1, US3-2, US3-4, EC-1
- **FR-003**: In the app a note is visible only to the team's viewers and managers, the member it is about and, for a child, each of its guardians, whoever wrote it (OpenAPI 1.39.0, decision 125). Member editors read it only through the member export, and every export is logged. → US3-3
- **FR-004**: Weekly series keep their local time and every copy its own deadline. → US1-2, US1-3, US1-4, EC-2
- **FR-005**: Each person sees exactly the schedules of their own and their children's teams, and team viewers those of their teams; a single event opens only for them. → US2-1, US2-5
- **FR-006**: *Start* and *My schedule* list per person (the member first, then the children by name), by week from Monday, only answers still possible; *Yes to all* groups hold at most 60 trainings each. → US2-2, US2-3, US2-4, EC-3

### Key Entities

- **Team event** (kind, title, time, place, notes, cancelled, series), **Answer** (Yes, No, Maybe, note).

## Success Criteria *(mandatory)*

- **SC-001**: Every acceptance scenario above names at least one passing test (checked by `dev/check-spec-tests.py`).
