# Feature Specification: My profile

**Feature Branch**: `004-my-profile` (backwards spec; built before Spec Kit)

**Created**: 2026-12-16

**Status**: Implemented

**Input**: [features.md](../../docs/features.md), *My profile*. Describes `main` on 2026-12-16.

**Code**: `apps/api/src/main/kotlin/org/openclub/api/members/MyProfile*.kt`, `apps/api/src/main/kotlin/org/openclub/api/auth/SignInHttpRoutes.kt`, `apps/web/src/{MyProfile,SignIns}.tsx`, `apps/web/src/{myProfile,signIns}.ts`

## User Scenarios & Testing *(mandatory)*

### User Story 1 - My own record and contacts (Priority: P1)

Every member sees their own record (name, birth date, gender, role, teams, email, phone, player flag, public listing and J+S number) and keeps their own email and phone up to date.

**Why this priority**: members keep their contacts current without asking the administration.

**Independent Test**: read one's own profile and change one's email.

**Acceptance Scenarios**:

1. **Given** a signed-in member, **When** they open their profile, **Then** they read exactly their own record. Test: `apps/api/src/test/kotlin/org/openclub/api/members/MyProfileHttpTest.kt::aMemberReadsExactlyTheirOwnRecord`, `apps/web/src/myProfile.test.ts::accepts exactly the documented record`
2. **Given** their profile, **When** they change their contacts, **Then** only email and phone change, and only at the version they read; an adult keeps both an email and a phone. Test: `apps/api/src/test/kotlin/org/openclub/api/members/MyProfileHttpTest.kt::aMemberChangesOnlyTheirOwnContactsAtTheVersionTheyRead`, `apps/web/src/myProfile.test.ts::sends only email and phone with the version and CSRF token`
3. **Given** their name in the public list, **When** the member or an editor takes it off, **Then** it no longer shows there. Test: `apps/api/src/test/kotlin/org/openclub/api/members/MyProfileHttpTest.kt::aMemberOrAnEditorTakesANameOffThePublicList`, `apps/web/src/myProfile.test.ts::switches the public listing with the version and returns the new one`

---

### User Story 2 - Where I am signed in (Priority: P2)

A member sees where they are signed in, with a rough device name, and signs out one device or all others.

**Why this priority**: a lost phone or a shared computer must be signed out remotely.

**Independent Test**: sign in twice, list the sign-ins, end the other.

**Acceptance Scenarios**:

1. **Given** several sign-ins, **When** a person lists them, **Then** they see and end only their own. Only sign-ins that have not expired are listed, the current one first, then the most recently used; *sign out all others* also removes their expired ones and counts them. Test: `apps/api/src/test/kotlin/org/openclub/api/auth/SignInHttpTest.kt::aPersonSeesAndEndsOnlyTheirOwnSignIns`
2. **Given** the list, **When** they end one sign-in or all others, **Then** the request carries the CSRF token, and the server refuses either without it. Test: `apps/web/src/signIns.test.ts::ends one sign-in or all others with the CSRF token`, `apps/api/src/test/kotlin/org/openclub/api/auth/SignInHttpTest.kt::aPersonSeesAndEndsOnlyTheirOwnSignIns`
3. **Given** a sign-in, **When** it is listed, **Then** the device is named in the page's language. Test: `apps/web/src/signIns.test.ts::names the device in the page language`

### Edge Cases

- A malformed list body is refused. Test: `apps/web/src/signIns.test.ts::reads the list uncached and refuses a malformed body`
- A revoked identity cannot keep reading with an old session. Test: `apps/api/src/test/kotlin/org/openclub/api/auth/AuthSessionsTest.kt::revokedIdentityInvalidatesSessionReadsWithoutSlidingExpiry`

## Requirements *(mandatory)*

### Functional Requirements

- **FR-001**: A member reads only their own record through *My profile*. → US1-1, EC-2
- **FR-002**: A member changes only their own email and phone, at the version they read. → US1-2, EC-1
- **FR-003**: A signed-in person, with or without a member record, lists and ends only their own sign-ins. → US2-1, US2-2, US2-3
- **FR-004**: A member or an editor can take the member's name off the public list. → US1-3

### Key Entities

- **Member** (own record), **Session** (device name, last use).

## Success Criteria *(mandatory)*

- **SC-001**: Every acceptance scenario above names at least one passing test (checked by `dev/check-spec-tests.py`).
