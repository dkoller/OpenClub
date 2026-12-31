# Feature Specification: Absences and calendar

**Feature Branch**: `011-absences-and-calendar` (backwards spec; built before Spec Kit)

**Created**: 2026-12-16

**Status**: Implemented

**Input**: [features.md](../../docs/features.md), *Absences and calendar*. Describes the behaviour on `main` on 2026-12-16.

**Code**: `apps/api/src/main/kotlin/org/openclub/api/teams/Absence*.kt`, `apps/api/src/main/kotlin/org/openclub/api/calendar/*.kt`, `apps/web/src/{Absences,CalendarFeed}.tsx`, `apps/web/src/{absences,calendarFeed}.ts`

## User Scenarios & Testing *(mandatory)*

### User Story 1 - Days away (Priority: P1)

Members, or parents for a child (while the guardianship lasts: under the club's adult age and not archived, see 016
FR-003), enter days away, which count as *No*; an explicit answer wins.

**Why this priority**: saves answering every event during holidays.

**Independent Test**: enter an absence for today and see today's event answered No.

**Acceptance Scenarios**:

1. **Given** members and guardians, **When** they enter and delete absences, **Then** the rules apply (own or a current minor child, from today for at most a year (the last day at most 365 days after the first) and at most two years ahead (the last day at most 730 days after today), at most 20 current or future absences per person, no reason field; an optional note of at most 100 characters, which each guardian of a child sees, whoever wrote it). Test: `apps/api/src/test/kotlin/org/openclub/api/teams/AnswerNotesHttpTest.kt::bothGuardiansReadTheNotesAboutTheirChildAndNoOtherMemberDoes`, `apps/api/src/test/kotlin/org/openclub/api/teams/AbsenceHttpTest.kt::membersAndGuardiansEnterAndDeleteAbsencesWithinTheRules`, `apps/api/src/test/kotlin/org/openclub/api/teams/AbsenceHttpTest.kt::anAbsenceMayLastAFullYearAndEndTwoYearsAhead`, `apps/api/src/test/kotlin/org/openclub/api/teams/AbsenceHttpTest.kt::aGuardianActsOnlyForACurrentMinor`, `apps/api/src/test/kotlin/org/openclub/api/teams/AnswerNotesHttpTest.kt::anAbsenceNoteStandsNextToTheImpliedNo`, `apps/web/src/absences.test.ts::reads, creates and deletes with the documented requests`
2. **Given** an absence, **When** events fall in it, **Then** it answers No where nobody answered and an explicit answer wins. Test: `apps/api/src/test/kotlin/org/openclub/api/teams/AbsenceHttpTest.kt::anAbsenceAnswersNoWhereNobodyAnsweredAndAnExplicitAnswerWins`
3. **Given** an absence for today in the browser, **When** it is entered, **Then** it is listed and can be deleted. Test: `dev/auth-e2e/club-e-teams-events.spec.js::an absence for today is listed and deleted`

---

### User Story 2 - Private calendar link (Priority: P2)

A private calendar link shows one's own and the children's events in any phone calendar; it ends when replaced,
revoked, archived or unlinked.

**Why this priority**: families live in their phone calendar.

**Independent Test**: create a link, read it, revoke it.

**Acceptance Scenarios**:

1. **Given** a member, **When** they create a feed, **Then** it holds their own and their current minor children's events (a child who comes of age leaves it, though the guardianship row stays), from four weeks back to six months ahead. Test: `apps/api/src/test/kotlin/org/openclub/api/calendar/CalendarFeedHttpTest.kt::aMemberCreatesAFeedWithTheirOwnAndTheirChildrensEvents`, `apps/api/src/test/kotlin/org/openclub/api/calendar/CalendarFeedHttpTest.kt::aChildWhoCameOfAgeLeavesTheGuardiansFeed`, `dev/auth-e2e/club-e-teams-events.spec.js::my schedule and a calendar link that ends when revoked`
2. **Given** a feed, **When** it is replaced, revoked, or the member is archived or unlinked, **Then** it stops working. Test: `apps/api/src/test/kotlin/org/openclub/api/calendar/CalendarFeedHttpTest.kt::aFeedEndsWhenReplacedRevokedArchivedOrUnlinked`, `apps/web/src/calendarFeed.test.ts::revokes with CSRF`
3. **Given** a refused feed request, **When** it is answered, **Then** it reveals nothing. Test: `apps/api/src/test/kotlin/org/openclub/api/calendar/CalendarFeedHttpTest.kt::refusalsRevealNothing`
4. **Given** events, **When** the feed is written, **Then** they are in UTC with escaped text, without answer counts, and lines longer than 75 octets are folded without splitting a character. Test: `apps/api/src/test/kotlin/org/openclub/api/calendar/IcalTest.kt::eventsAreWrittenInUtcWithEscapedTextAndNoCounts`, `apps/api/src/test/kotlin/org/openclub/api/calendar/IcalTest.kt::longLinesAreFoldedAt75OctetsWithoutSplittingCharacters`
5. **Given** a feed secret, **When** it is created, **Then** it is long and random and only its hash is kept. Test: `apps/api/src/test/kotlin/org/openclub/api/calendar/IcalTest.kt::secretsAreLongRandomAndOnlyTheirHashIsKept`, `apps/api/src/test/kotlin/org/openclub/api/calendar/CalendarFeedHttpTest.kt::aMemberCreatesAFeedWithTheirOwnAndTheirChildrensEvents`

## Requirements *(mandatory)*

### Functional Requirements

- **FR-001**: Absences count as No unless an explicit answer exists; they have no reason field, only an optional note of at most 100 characters that the team's viewers and managers, the member and a child's guardians see (OpenAPI 1.39.0, decision 125). A person has at most 20 current or future absences; a guardian enters them for a current minor child. → US1-1, US1-2, US1-3
- **FR-002**: A calendar feed shows only the owner's and their current minor children's events, from four weeks back to six months ahead, and ends on revoke, replacement, archive or unlink. → US2-1, US2-2, US2-3, US2-4, US2-5

### Key Entities

- **Absence** (member, from, to), **Calendar feed** (member, hashed secret).

## Success Criteria *(mandatory)*

- **SC-001**: Every acceptance scenario above names at least one passing test (checked by `dev/check-spec-tests.py`).
