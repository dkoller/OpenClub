# Feature Specification: Match day and J+S

**Feature Branch**: `007-match-day-and-js` (backwards spec; built before Spec Kit)

**Created**: 2026-12-16

**Status**: Implemented

**Input**: [features.md](../../docs/features.md), *Match day and J+S*. Describes the behaviour on `main` on 2026-12-16.

**Code**: `apps/api/src/main/kotlin/org/openclub/api/teams/{EventSquads,EventPresence}.kt`, `apps/web/src/{SquadPanel,PresencePanel}.tsx`, `apps/web/src/{squads,presence}.ts`, `apps/api/src/main/kotlin/org/openclub/api/teams/{EventAnswerHttpRoutes,EventCoachRoutes,TeamRouteChecks,TeamRouteInputs}.kt`

## User Scenarios & Testing *(mandatory)*

### User Story 1 - Call up a squad (Priority: P1)

Coaches call up a squad for a match with meeting time and place; each player or guardian sees only their own call-up,
and each newly called member is emailed once.

**Why this priority**: match day organisation.

**Independent Test**: call up three players and read the call-up as one of them.

**Acceptance Scenarios**:

1. **Given** a match, **When** the team's manager calls up team members before the match, **Then** it is saved, and only managers of the match's own team may do it; a match that started or was cancelled cannot be changed (409). A squad has at most 500 members and a meeting point of at most 200 characters. Test: `apps/api/src/test/kotlin/org/openclub/api/teams/EventSquadHttpTest.kt::onlyTheTeamsManagersCallUpTeamMembersBeforeTheMatch`, `apps/api/src/test/kotlin/org/openclub/api/teams/EventSquadHttpTest.kt::theCoachCallsUpAndTheCalledAreEmailedOnce`, `apps/web/src/squads.test.ts::saves the called members with the meeting details`
2. **Given** a call-up, **When** it is saved, **Then** each newly called member is emailed once, not on later saves (a member removed and called again is emailed again), and the switch turns the email off. Test: `apps/api/src/test/kotlin/org/openclub/api/teams/EventSquadHttpTest.kt::theCoachCallsUpAndTheCalledAreEmailedOnce`, `apps/api/src/test/kotlin/org/openclub/api/teams/EventSquadHttpTest.kt::theSwitchStopsTheEmailAndLeavingTheTeamLeavesTheSquad`
3. **Given** a squad, **When** members and guardians look, **Then** each sees only their own status. Test: `apps/api/src/test/kotlin/org/openclub/api/teams/EventSquadHttpTest.kt::membersAndGuardiansSeeOnlyTheirOwnStatus`
4. **Given** a meeting time after kick-off, **When** it is entered, **Then** it moves to the evening before and the match day stays. Test: `apps/web/src/squads.test.ts::keeps the match day and moves a time after kick-off to the evening before`

---

### User Story 2 - Tick who came and export for J+S (Priority: P1)

Once the event started, the coach ticks who actually came and downloads the file for the J+S attendance import (NDS);
editors keep each member's J+S person number. Records are kept 10 years (decision 111).

**Why this priority**: J+S subsidies depend on it.

**Independent Test**: tick attendance, download the J+S file.

**Acceptance Scenarios**:

1. **Given** an event that started and was not cancelled, **When** the coach records who came, **Then** it is saved; a cancelled event is refused (409). Someone already recorded keeps the role first recorded. The people are the team's active members as participants and the active members with a team-scoped manager grant for the team as leaders (a leader in the team counts as leader). Test: `apps/api/src/test/kotlin/org/openclub/api/teams/EventPresenceHttpTest.kt::theCoachRecordsWhoCameOnceTheEventStarted`, `apps/api/src/test/kotlin/org/openclub/api/teams/EventPresenceHttpTest.kt::theFileLeavesOutEarlierCancelledAndOtherEvents`, `apps/web/src/presence.test.ts::saves the ticked IDs with the CSRF token and maps the answers`
2. **Given** presence records, **When** someone reads or records them, **Then** only the team's managers can, and only for the event's people. Test: `apps/api/src/test/kotlin/org/openclub/api/teams/EventPresenceHttpTest.kt::onlyTheTeamsManagersMayReadOrRecordAndOnlyTheEventsPeople`, `apps/web/src/presence.test.ts::reads exactly the documented shape and hides itself without the right`
3. **Given** a date range, **When** the coach downloads the J+S file, **Then** it covers the trainings and matches that started in the range and were not cancelled (by default the 12 months up to today, at most 366 days; a match row has no time, duration or place), it lists the people with a J+S number, and the check names the rest and every training with recorded presence but no place. Only the file download, never the check, logs one export event per person in the file, and it is refused for a cross-site request. Test: `apps/api/src/test/kotlin/org/openclub/api/teams/EventPresenceHttpTest.kt::theJsFileListsNumberedPeopleAndTheCheckNamesTheRest`, `apps/api/src/test/kotlin/org/openclub/api/teams/EventPresenceHttpTest.kt::theCheckNamesStartedTrainingsWithoutAPlace`, `apps/api/src/test/kotlin/org/openclub/api/teams/EventPresenceHttpTest.kt::theFileLeavesOutEarlierCancelledAndOtherEvents`, `apps/web/src/presence.test.ts::checks the J+S file and builds its address for the same range`
4. **Given** a member, **When** an editor sets the J+S number, **Then** it applies at the member's version. Test: `apps/api/src/test/kotlin/org/openclub/api/teams/EventPresenceHttpTest.kt::editorsSetTheJsNumberWithTheMembersVersion`
5. **Given** a recorded presence, **When** the member leaves the team, **Then** the record stays, and it is kept 10 years with its event. Test: `apps/api/src/test/kotlin/org/openclub/api/teams/EventPresenceHttpTest.kt::aRecordOutlivesTheTeamAssignment`, `apps/api/src/test/kotlin/org/openclub/api/database/RetentionCleanupTest.kt::recordedAttendanceKeepsItsEventForTenYears`

### Edge Cases

- A squad save waiting on a concurrent unassignment then refuses the member. Test: `apps/api/src/test/kotlin/org/openclub/api/teams/EventSquadHttpTest.kt::aSquadSaveWaitsForAConcurrentUnassignAndThenRefusesTheMember`
- The squad panel hides itself for non-matches and non-managers. Test: `apps/web/src/squads.test.ts::reads strictly and hides itself for non-matches and non-managers`, `apps/web/src/squads.test.ts::shows the squad panel only for a match the reader may manage`

## Requirements *(mandatory)*

### Functional Requirements

- **FR-001**: Only a team's managers call up a squad and record presence. → US1-1, US2-2, US2-1, EC-1, EC-2
- **FR-002**: Each called player or guardian sees only their own call-up. → US1-3
- **FR-003**: Presence is kept 10 years with its event, earlier only with the member's erasure. → US2-5
- **FR-004**: The J+S file covers started, uncancelled trainings and matches and contains only people with a J+S number; the check names the others and the trainings with recorded presence but no place; each download is logged per exported person. → US2-3, US2-4
- **FR-005**: Called players and their guardians are emailed once per call-up, not on re-saves, unless they switched it off. → US1-2
- **FR-006**: A meeting time after kick-off is taken as the evening before; the match day stays. → US1-4

### Key Entities

- **Squad** (event, meeting time and place, members), **Presence** (event, member, role), **J+S number** (member).

## Success Criteria *(mandatory)*

- **SC-001**: Every acceptance scenario above names at least one passing test (checked by `dev/check-spec-tests.py`).
