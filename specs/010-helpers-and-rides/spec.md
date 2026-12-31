# Feature Specification: Helpers and rides

**Feature Branch**: `010-helpers-and-rides` (backwards spec; built before Spec Kit)

**Created**: 2026-12-16

**Status**: Implemented

**Input**: [features.md](../../docs/features.md), *Helpers and rides*. Describes the behaviour on `main` on 2026-12-16.

**Code**: `apps/api/src/main/kotlin/org/openclub/api/teams/{EventShifts,EventShiftHttpRoutes,Rides,RideHttpRoutes,TeamRouteChecks}.kt`, `apps/web/src/{ShiftsPanel,RidesPanel,HelpersMissing}.tsx`, `apps/web/src/{shifts,rides,schedule}.ts`

## User Scenarios & Testing *(mandatory)*

### User Story 1 - Helper shifts (Priority: P1)

Team managers create helper shifts per event; the team signs up until the start; an overview shows shifts that still
need people, and an email goes out a week ahead.

**Why this priority**: every home match and tournament needs helpers.

**Independent Test**: create a shift with two places, sign up two people, try a third.

**Acceptance Scenarios**:

1. **Given** a team manager, **When** they create, change or delete shifts, **Then** only their team's shifts change, within the limits (a title of 1–200 characters, 1–100 places, at most 24 hours, starting at most a day before the event's start and ending at most a day after its end; at most 50 shifts per event). Test: `apps/api/src/test/kotlin/org/openclub/api/teams/EventShiftHttpTest.kt::managersCreateChangeAndDeleteShiftsOfTheirTeamOnly`, `apps/api/src/test/kotlin/org/openclub/api/teams/EventShiftHttpTest.kt::shiftLimitsHoldOnBothSides`, `apps/web/src/shifts.test.ts::writes with CSRF and maps every outcome`
2. **Given** a shift, **When** someone signs up, **Then** who may act, the capacity and the closing at the start are respected. Test: `apps/api/src/test/kotlin/org/openclub/api/teams/EventShiftHttpTest.kt::signingUpRespectsWhoMayActCapacityAndClosing`
3. **Given** shifts, **When** people look, **Then** the team, guardians of its current minor members, and the team's viewers and managers see them with names and others see nothing. Test: `apps/api/src/test/kotlin/org/openclub/api/teams/EventShiftHttpTest.kt::theTeamSeesShiftsWithNamesAndOthersSeeNothing`, `apps/api/src/test/kotlin/org/openclub/api/teams/EventShiftHttpTest.kt::aGuardianSeesTheShiftsOnlyWhileTheChildIsAMinor`
4. **Given** open places, **When** a manager opens the overview, **Then** it lists open places of their teams only, as counts: shifts that have not started and start within the next 14 days, of events that are not cancelled, at most 100 and marked when there are more. Test: `apps/api/src/test/kotlin/org/openclub/api/teams/EventShiftHttpTest.kt::unfilledOverviewListsOpenPlacesOfManagedTeamsOnly`, `apps/api/src/test/kotlin/org/openclub/api/teams/EventShiftHttpTest.kt::theUnfilledOverviewListsAtMost100AndSaysWhenThereAreMore`, `apps/web/src/shifts.test.ts::accepts exactly the documented counts-only shape`
5. **Given** a shift with free places a week ahead, **When** reminders run, **Then** *Helpers wanted* goes once to the team, not to those already helping. Test: `apps/api/src/test/kotlin/org/openclub/api/notifications/NotificationRemindersTest.kt::helpersWantedGoesOncePerShiftToTheTeamButNotToThoseAlreadyHelping`
6. **Given** a volunteer who leaves the team, **When** they leave, **Then** their sign-ups end. Test: `apps/api/src/test/kotlin/org/openclub/api/teams/EventShiftHttpTest.kt::leavingTheTeamEndsTheSignUps`

---

### User Story 2 - Carpooling (Priority: P1)

Team members and guardians offer and book rides; driver and booked passengers see each other's phone; a free seat is
offered on *Start* to a child who is coming.

**Why this priority**: parents organise rides every weekend.

**Independent Test**: offer a ride with two seats, book one, check who sees which phone.

**Acceptance Scenarios**:

1. **Given** team members and guardians, **When** they offer rides, **Then** they can and others cannot, one offer per driver and event, within the limits (1–8 seats, a meeting point of 1–200 characters, departing from a day before the event's start until its end); only the driver changes a ride, not the team's managers or viewers, and the driver or a manager of the event's team (not of another team) removes it, its bookings going with it. Test: `apps/api/src/test/kotlin/org/openclub/api/teams/RideHttpTest.kt::teamMembersAndGuardiansOfferRidesOthersCannot`, `apps/api/src/test/kotlin/org/openclub/api/teams/RideHttpTest.kt::rideLimitsHoldOnBothSides`, `apps/api/src/test/kotlin/org/openclub/api/teams/RideHttpTest.kt::aGuardianSeesTheRidesOnlyWhileTheChildIsAMinor`
2. **Given** a ride, **When** someone books, **Then** seats, closing (no booking or cancelling after departure, no booking for a cancelled event) and who may act are respected. Test: `apps/api/src/test/kotlin/org/openclub/api/teams/RideHttpTest.kt::bookingRespectsSeatsClosingAndWhoMayAct`
3. **Given** a booking, **When** phones are shown, **Then** they go only between the driver and the people they carry (an adult passenger's own phone; for a child, the booking guardian's). Test: `apps/api/src/test/kotlin/org/openclub/api/teams/RideHttpTest.kt::phonesGoOnlyBetweenADriverAndThePeopleTheyCarry`
4. **Given** a former guardian, **When** the link ends, **Then** their offer and phone disappear and they no longer see the driver's phone or get ride requests. Test: `apps/api/src/test/kotlin/org/openclub/api/teams/RideHttpTest.kt::aFormerGuardiansOfferAndPhoneDisappear`, `apps/api/src/test/kotlin/org/openclub/api/teams/RideHttpTest.kt::aFormerGuardianInTheTeamNoLongerSeesTheDriversPhone`, `apps/api/src/test/kotlin/org/openclub/api/teams/RideHttpTest.kt::aFormerGuardiansOldOfferGetsNoRideWantedMessage`
5. **Given** a ride request, **When** others look, **Then** it is seen like the rides and ends with a booked seat on a ride that covers its direction, the team or the event; it can no longer be made once the event has started or is cancelled; and it is part of the export. Test: `apps/api/src/test/kotlin/org/openclub/api/teams/RideHttpTest.kt::aRideRequestIsSeenLikeTheRidesAndEndsWithABookedSeat`, `apps/api/src/test/kotlin/org/openclub/api/teams/RideHttpTest.kt::aRideRequestEndsWithTheTeamAndTheEventAndIsExported`
6. **Given** a child who is coming, **When** *Start* is shown, **Then** the earliest ride there (or both ways) with a free seat is offered, and nothing when it does not fit. Test: `apps/web/src/schedule.test.ts::offers the earliest ride there with a free seat to the child who is coming`, `apps/web/src/schedule.test.ts::stays quiet when nobody is coming, the seat is booked, the family drives, or no ride fits`

## Requirements *(mandatory)*

### Functional Requirements

- **FR-001**: Shifts and rides are visible to the event's team, guardians of its current minor members, and the team's viewers and managers only; sign-up closes at the shift's start and booking at departure. → US1-2, US1-3, US2-2, US2-1, US2-5
- **FR-002**: The carpooling phone exception is the only case where members see each other's phone: driver and booked passengers only. → US2-3
- **FR-003**: Leaving the team or the guardian link ends sign-ups, offers and phone visibility. → US1-6, US2-4
- **FR-004**: Only a team's managers change its shifts; they see their teams' open places in the next 14 days as counts (at most 100, marked when there are more), and *Helpers wanted* goes once, not to those already helping. → US1-1, US1-4, US1-5
- **FR-005**: *Start* offers the earliest ride there with a free seat for a child who is coming, and nothing when none fits. → US2-6
- **FR-006**: Only its driver changes a ride; its driver or a manager of the event's team removes it, which ends its bookings and the phones shared through them. → US2-1

### Key Entities

- **Shift**, **Shift sign-up**, **Ride**, **Passenger booking**, **Ride request**.

## Success Criteria *(mandatory)*

- **SC-001**: Every acceptance scenario above names at least one passing test (checked by `dev/check-spec-tests.py`).
