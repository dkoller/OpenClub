# Feature Specification: Announcements

**Feature Branch**: `014-announcements` (backwards spec; built before Spec Kit)

**Created**: 2026-12-16

**Status**: Implemented

**Input**: [features.md](../../docs/features.md), *Announcements*. Describes the behaviour on `main` on 2026-12-16.

**Code**: `apps/api/src/main/kotlin/org/openclub/api/announcements/*.kt`, `apps/web/src/Announcements.tsx`, `apps/web/src/announcements.ts`

## User Scenarios & Testing *(mandatory)*

### User Story 1 - Post to the club or a team (Priority: P2)

The board (permission `POST_ANNOUNCEMENTS`) posts to the whole club, coaches to their team; members see what concerns
them and their children until the show-until date.

**Why this priority**: replaces the club newsletter for current notices.

**Independent Test**: post club-wide and to one team, read as a guardian and as a stranger.

**Acceptance Scenarios**:

1. **Given** the board and coaches, **When** they post, **Then** the board posts club-wide, coaches to their team, and everyone sees their own, a guardian also the team of a child who is a current minor, until the show-until date. Test: `apps/api/src/test/kotlin/org/openclub/api/announcements/AnnouncementHttpTest.kt::theBoardPostsClubWideCoachesTheirTeamAndEveryoneSeesTheirOwn`, `apps/api/src/test/kotlin/org/openclub/api/announcements/AnnouncementHttpTest.kt::aGuardianSeesAChildsTeamOnlyWhileTheChildIsAMinor`, `apps/api/src/test/kotlin/org/openclub/api/announcements/AnnouncementHttpTest.kt::theTitleHasNoControlCharactersAndTheTextOnlyLineBreaksAndTabs`, `apps/web/src/announcements.test.ts::posts, edits and deletes with CSRF and trimmed text`
2. **Given** an announcement with line breaks, **When** it is shown, **Then** the breaks stay and it is never rendered as HTML. Test: `dev/auth-e2e/club-f-administration.spec.js::an announcement keeps its line breaks and is never HTML`

## Requirements *(mandatory)*

### Functional Requirements

- **FR-001**: Club-wide posts need `POST_ANNOUNCEMENTS`; team posts need management of that team. Posting also notifies the readers as the notifications spec (013) describes. → US1-1
- **FR-002**: Members see announcements for the club, their teams and the teams of their children who are current minors, until the show-until date; whoever manages a team also sees its announcements. At most the 100 newest are listed. → US1-1
- **FR-003**: Announcement text is shown as plain text, never as HTML. → US1-2
- **FR-004**: Whoever may post an announcement may also edit and delete it. → US1-1
- **FR-005**: A title has 1–200 characters without control characters, and the text 1–5,000 (trimmed; line breaks and tabs are its only control characters, CR LF is stored as LF and a lone CR is refused); it is shown until a date from today to a year ahead, 60 days unless set. → US1-1

### Key Entities

- **Announcement** (title, body, team or club-wide, show-until date).

## Success Criteria *(mandatory)*

- **SC-001**: Every acceptance scenario above names at least one passing test (checked by `dev/check-spec-tests.py`).
