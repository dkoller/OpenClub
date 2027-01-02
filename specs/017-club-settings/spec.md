# Feature Specification: Club settings

**Feature Branch**: `017-club-settings` (backwards spec; built before Spec Kit)

**Created**: 2026-12-16

**Status**: Implemented

**Input**: [features.md](../../docs/features.md), *Club settings*. Describes the behaviour on `main` on 2026-12-16.

**Code**: `apps/api/src/main/kotlin/org/openclub/api/club/{ClubLook,ClubLookRoutes,ClubNameRoutes,ClubPlayerPolicyRoutes,ClubSettings,ClubAdminWrite,SingleClubRoutes}.kt`, `apps/api/src/main/kotlin/org/openclub/api/members/PublicMemberNames.kt`, `apps/web/src/{ClubLook,ClubSettings,PublicMembers}.tsx`, `apps/web/src/{clubLook,policy,publicClub,publicMembers}.ts`

## User Scenarios & Testing *(mandatory)*

### User Story 1 - Name, colours and logo (Priority: P2)

The administrator sets the club's name, colour, optional accent, heading style, button shape and logo; everyone sees them.

**Why this priority**: members recognise their club.

**Independent Test**: set colour and logo, sign in as another member.

**Acceptance Scenarios**:

1. **Given** an administrator, **When** they change the club's name, **Then** it needs a verified administrator with a live grant, origin and CSRF, spaces around the name are trimmed, it is then 1 to 200 characters without control characters, and it is shown. Test: `apps/api/src/test/kotlin/org/openclub/api/club/SingleClubRoutesTest.kt::clubNameMutationRequiresVerifiedAdminLiveGrantOriginAndCsrf`, `apps/api/src/test/kotlin/org/openclub/api/club/ClubSettingsHttpInputAndEscalationTest.kt::malformedSettingsFromAnAdminAre400`, `apps/api/src/test/kotlin/org/openclub/api/club/ClubSettingsHttpInputAndEscalationTest.kt::theClubNameAcceptsTwoHundredCharacters`, `apps/api/src/test/kotlin/org/openclub/api/club/ClubSettingsHttpInputAndEscalationTest.kt::theClubNameAcceptsOneCharacterAndIsStoredTrimmed`, `dev/auth-e2e/club-a-profile.spec.js::the club name is changed and shown, and the public list names the administrator`
2. **Given** a colour, **When** it is saved, **Then** only an administrator can, and only a colour that white text is readable on (WCAG AA: a contrast of at least 4.5:1); no colour (null) returns to the default colour; the page's *Default look* also sends no accent, which clears it. Test: `apps/api/src/test/kotlin/org/openclub/api/club/ClubLookHttpTest.kt::onlyAnAdministratorSetsAReadableColour`, `apps/api/src/test/kotlin/org/openclub/api/club/ClubLookHttpTest.kt::theContrastRuleMatchesWcag`, `apps/web/src/clubLook.test.ts::measures white text on the colour as WCAG does`
3. **Given** an accent, heading style or button shape, **When** saved, **Then** any valid hex accent and only the two known styles are accepted, and they stay when left out. Test: `apps/api/src/test/kotlin/org/openclub/api/club/ClubLookHttpTest.kt::theAccentAcceptsAnyHexButRejectsInvalid`, `apps/api/src/test/kotlin/org/openclub/api/club/ClubLookHttpTest.kt::headingStyleAndButtonShapeAreOneOfTheTwoKnownValuesAndStayWhenLeftOut`
4. **Given** a logo, **When** uploaded, **Then** only a real PNG or JPEG of at most 200 KiB is accepted (its first bytes match the declared type, and it is longer than that signature: more than 8 bytes for PNG, more than 3 for JPEG), and it is served to everyone, signed in or not, as the club's name, colours and style are, because the sign-in page shows them. Test: `apps/api/src/test/kotlin/org/openclub/api/club/ClubLookHttpTest.kt::onlyARealPngOrJpegUpToTheLimitBecomesTheLogo`, `apps/api/src/test/kotlin/org/openclub/api/club/ClubLookHttpTest.kt::aLogoMustBeLongerThanItsSignature`, `apps/web/src/clubLook.test.ts::sends the picture itself with its type, and removes it`
5. **Given** colour and logo set, **When** members open the app, **Then** everyone sees them. Test: `dev/auth-e2e/club-f-administration.spec.js::the administrator gives the app the club colour and logo, and everyone sees them`

---

### User Story 2 - Adult age and player gender (Priority: P2)

The administrator sets the adult age (13 to 25, default 18) and whether players need a gender; a stricter rule needs
existing members to comply.

**Why this priority**: decides guardianships, contacts and J+S data.

**Independent Test**: change the adult age and the gender rule and edit a member.

**Acceptance Scenarios**:

1. **Given** the settings, **When** saved, **Then** only whole numbers from 13 to 25 are accepted. Test: `apps/web/src/policy.test.ts::accepts only whole numbers from 13 to 25`, `apps/api/src/test/kotlin/org/openclub/api/club/ClubSettingsHttpInputAndEscalationTest.kt::malformedSettingsFromAnAdminAre400`, `apps/api/src/test/kotlin/org/openclub/api/club/ClubSettingsHttpInputAndEscalationTest.kt::theAdultAgeAcceptsThirteenAndTwentyFive`
2. **Given** a stricter rule, **When** it is set, **Then** existing members must comply, also against an uncommitted insert, and the route answers 409. Test: `apps/api/src/test/kotlin/org/openclub/api/club/SingleClubRoutesTest.kt::clubNameMutationRequiresVerifiedAdminLiveGrantOriginAndCsrf`, `apps/api/src/test/kotlin/org/openclub/api/members/ClubPolicyChangeTest.kt::stricterPolicyRequiresExistingMembersToBeCompliant`, `apps/api/src/test/kotlin/org/openclub/api/members/ClubPolicyChangeTest.kt::uncommittedMemberInsertBlocksPolicyChangeUntilItCanBeRechecked`
3. **Given** the browser, **When** the rules change, **Then** they apply to the member form, and conflicts show next to the setting. Test: `dev/auth-e2e/club-c-guardians-settings.spec.js::the player gender rule and the adult age apply to the member form`, `dev/auth-e2e/club-c-guardians-settings.spec.js::policy conflicts and failures are shown next to the setting and recover`

---

### User Story 3 - Public member list (Priority: P3)

Public member lists show adults' full names and minors' first name plus surname initial, nothing private.

**Why this priority**: lets visitors see the club without exposing data.

**Independent Test**: read the list signed out.

**Acceptance Scenarios**:

1. **Given** the public list, **When** read signed out, **Then** it names only active members who have not taken their name off the list (004 US1-3), minors are masked and no private field leaks. Test: `apps/api/src/test/kotlin/org/openclub/api/members/PublicMemberNamesTest.kt::anonymousDirectoryMasksMinorsAndNeverLeaksPrivateFields`, `apps/api/src/test/kotlin/org/openclub/api/AuthAndPublicRoutesInputTest.kt::anonymousMemberListIgnoresInputAndAcceptsOnlyGet`

### Edge Cases

- Callers without the administrator grant get 403, also for the colour and the logo (setting and removing it). Test: `apps/api/src/test/kotlin/org/openclub/api/club/ClubSettingsHttpInputAndEscalationTest.kt::settingsRequestsFromCallersWithoutTheAdminGrantAre403`, `apps/api/src/test/kotlin/org/openclub/api/club/ClubLookHttpTest.kt::onlyAnAdministratorSetsAReadableColour`, `apps/api/src/test/kotlin/org/openclub/api/club/ClubLookHttpTest.kt::onlyARealPngOrJpegUpToTheLimitBecomesTheLogo`. Each write also checks the grant again in its own update, so a caller without it changes nothing even past the route's check. Test: `apps/api/src/test/kotlin/org/openclub/api/club/ClubLookHttpTest.kt::everySettingsWriteChecksTheAdminGrantItself`
- A member with a verified sign-in may read the club's settings (name, slug, adult age and player-gender rule); without a session the answer is 401, and without a linked member or a current identity it is 403. Test: `apps/api/src/test/kotlin/org/openclub/api/club/SingleClubRoutesTest.kt::requiresVerifiedSessionAndLinkedLocalMember`

## Requirements *(mandatory)*

### Functional Requirements

- **FR-001**: Only administrators change club settings; every signed-in member may read them. → US1-1, US1-2, EC-1, EC-2
- **FR-002**: The club colour must keep white text readable (WCAG AA, at least 4.5:1); the logo is a real PNG or JPEG of at most 200 KiB; the name is 1 to 200 characters. The name, colours, style and logo are public. → US1-1, US1-2, US1-4, US1-3, US1-5
- **FR-003**: The adult age is 13 to 25; a stricter rule needs existing members to comply. → US2-1, US2-2, US2-3
- **FR-004**: The public list shows adults' names and minors' first name plus initial, nothing private. → US3-1

### Key Entities

- **Club** (name, colour, accent, heading style, button shape, logo, adult age, player-gender rule).

## Success Criteria *(mandatory)*

- **SC-001**: Every acceptance scenario above names at least one passing test (checked by `dev/check-spec-tests.py`).
