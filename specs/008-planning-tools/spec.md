# Feature Specification: Planning tools

**Feature Branch**: `008-planning-tools` (backwards spec; built before Spec Kit)

**Created**: 2026-12-16

**Status**: Implemented

**Input**: [features.md](../../docs/features.md), *Planning tools*. Describes the behaviour on `main` on 2026-12-16.

**Code**: `apps/api/src/main/kotlin/org/openclub/api/venues/*.kt`, `apps/api/src/main/kotlin/org/openclub/api/teams/{BulkEvents,CoachMessages}.kt`, `apps/web/src/{VenuesPage,BulkEventsPanel,MessagePanel}.tsx`, `apps/web/src/{venues,bulkEvents,coachMessages}.ts`

## User Scenarios & Testing *(mandatory)*

### User Story 1 - Fields and halls without double booking (Priority: P1)

The administration keeps a list of fields and halls; an event can book one, never twice at the same time, and every
member sees when each is booked, without names.

**Why this priority**: double-booked halls are a frequent real problem.

**Independent Test**: book a hall, try to book it again at the same time.

**Acceptance Scenarios**:

1. **Given** venue managers, **When** they change the list, **Then** only they can, and every active member reads it (an account without an active membership is refused, 403); a name has 1–100 characters, and a name already taken, ignoring case, is refused (409), also on rename. Test: `apps/api/src/test/kotlin/org/openclub/api/venues/VenueHttpTest.kt::onlyVenueManagersChangeTheListEveryMemberReadsIt`, `dev/auth-e2e/club-f-administration.spec.js::a field or hall added by the administrator shows for every member`
2. **Given** a booked hall, **When** another event books it at the same time, **Then** it is refused, also when two coaches book at the same moment (409, not 503). Test: `apps/api/src/test/kotlin/org/openclub/api/venues/VenueHttpTest.kt::aVenueCannotBeBookedTwiceAtTheSameTime`, `apps/api/src/test/kotlin/org/openclub/api/venues/VenueHttpTest.kt::twoCoachesBookingTheSameHallAtTheSameMomentGetA409NotA503`
3. **Given** bookings, **When** members look, **Then** they see when each venue is booked without names, per week from Monday; bookings are read for 14 days by default and at most 62 days, at most 500 for one venue and 2,000 for all. Test: `apps/api/src/test/kotlin/org/openclub/api/venues/VenueHttpTest.kt::everyMemberSeesTheBookingsWithoutNames`, `apps/web/src/venues.test.ts::plans a week from Monday`
4. **Given** a cancelled event, **When** venues are read, **Then** the venue is free again; deleting a venue keeps its events. Test: `apps/api/src/test/kotlin/org/openclub/api/venues/VenueHttpTest.kt::cancellingFreesTheVenueAndEventsShowIt`, `apps/api/src/test/kotlin/org/openclub/api/venues/VenueHttpTest.kt::bulkMovesRespectTheVenueAndDeletingKeepsTheEvents`

---

### User Story 2 - Change many events at once (Priority: P2)

A team manager changes times or places of, or cancels, many future events at once, with a preview and one summary email.

**Why this priority**: a hall closure or a holiday moves a whole series.

**Independent Test**: preview and apply a time change to all trainings of a month.

**Acceptance Scenarios**:

1. **Given** a selection, **When** the manager previews, **Then** it counts and changes nothing. Test: `apps/api/src/test/kotlin/org/openclub/api/teams/BulkEventsHttpTest.kt::aPreviewCountsAndChangesNothing`, `apps/web/src/bulkEvents.test.ts::previews and applies, sending a place only for a new place`
2. **Given** new times, **When** applied, **Then** each event keeps its day, its deadline moves along, and a double booking is refused. Test: `apps/api/src/test/kotlin/org/openclub/api/teams/BulkEventsHttpTest.kt::newTimesKeepEachDayMoveTheDeadlineAndRefuseADoubleBooking`
3. **Given** a cancellation, **When** applied, **Then** only the chosen future events change and one summary is sent; reinstating un-cancels the chosen cancelled future events. Test: `apps/api/src/test/kotlin/org/openclub/api/teams/BulkEventsHttpTest.kt::cancellingChangesOnlyTheChosenFutureEventsAndSendsOneSummary`
4. **Given** a new place, **When** applied, **Then** trainings and matches get it. Test: `apps/api/src/test/kotlin/org/openclub/api/teams/BulkEventsHttpTest.kt::aNewPlaceForTrainingsAndMatches`
5. **Given** several teams, **When** changed, **Then** every team needs the right and the input is checked: at most 50 teams, a date range of at most 366 days, a new place of at most 200 characters; an unknown venue is refused (400). Test: `apps/api/src/test/kotlin/org/openclub/api/teams/BulkEventsHttpTest.kt::everyTeamNeedsTheRightAndTheInputIsChecked`, `apps/web/src/bulkEvents.test.ts::maps refusals`

---

### User Story 3 - Coach messages (Priority: P2)

A coach writes to everyone, the yes-sayers, those without an answer or the squad; the server sends it and no addresses
are shown.

**Why this priority**: replaces group chats with personal data in them.

**Independent Test**: send to "no answer yet" and check who receives it.

**Acceptance Scenarios**:

1. **Given** an audience, **When** the coach sends, **Then** it reaches those people and the guardians of children. Test: `apps/api/src/test/kotlin/org/openclub/api/teams/CoachMessageHttpTest.kt::eachAudienceReachesItsPeopleAndGuardiansForChildren`, `apps/web/src/coachMessages.test.ts::sends the audience, subject and text and reads the count`
2. **Given** someone who is not a team manager, **When** they send, **Then** it is refused, and input is checked; a message is possible until one day after the event ended, and to the squad only for a match (409). Test: `apps/api/src/test/kotlin/org/openclub/api/teams/CoachMessageHttpTest.kt::onlyTheTeamsManagersSendAndTheInputIsChecked`, `apps/web/src/coachMessages.test.ts::maps the refusals`
3. **Given** a member's switch, the send limit (10 messages per team in the last 24 hours) or no mail settings, **When** the coach sends, **Then** it respects them, and without email nothing is sent. Test: `apps/api/src/test/kotlin/org/openclub/api/teams/CoachMessageHttpTest.kt::theSwitchTheLimitAndNoMailConfiguration`, `apps/api/src/test/kotlin/org/openclub/api/teams/CoachMessageHttpTest.kt::withoutEmailNothingIsSent`

### Edge Cases

- A bulk change that would change more than 500 events is refused as a whole (409), and nothing changes; 500 are allowed. Test: `apps/api/src/test/kotlin/org/openclub/api/teams/BulkEventsHttpTest.kt::moreThanFiveHundredEventsAreRefusedAsAWhole`

## Requirements *(mandatory)*

### Functional Requirements

- **FR-001**: A venue is booked at most once at any time; members see bookings without names. → US1-2, US1-3, US1-4
- **FR-002**: Bulk changes need the right for every affected team, cover at most 500 events, are previewed and send one summary. → US2-1, US2-3, US2-5, US2-2, US2-4, EC-1
- **FR-003**: Coach messages are sent by the server to the chosen audience; addresses are never shown. → US3-1, US3-2, US3-3
- **FR-004**: Only venue managers change the list of fields and halls; every member reads it. → US1-1

### Key Entities

- **Venue**, **Booking** (event ↔ venue, time), **Coach message log** (time, team, event, audience, count; no text kept).

## Success Criteria *(mandatory)*

- **SC-001**: Every acceptance scenario above names at least one passing test (checked by `dev/check-spec-tests.py`).
