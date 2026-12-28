# Feature Specification: Members

**Feature Branch**: `001-members` (backwards spec; built before Spec Kit)

**Created**: 2026-12-16

**Status**: Implemented

**Input**: [features.md](../../docs/features.md), *Members*. Describes the behaviour on `main` on 2026-12-16.

**Code**: `apps/api/src/main/kotlin/org/openclub/api/members/Member{Archive,Creation,Csv,DetailsHttpRoute,DetailsRead,DetailsUpdate,Directory,Erasure,ErasureCli,ErasureHttpRoute,Export,ExportCli,FieldValidation,HttpRoutes,ListHttpRoutes,ListTransfer,PageCursor,PageHttpRoutes,Reactivation}.kt`, `apps/web/src/{MemberAdmin,MemberDetailsView,MemberListTransfer,ArchivedMembers}.tsx`, `apps/web/src/{members,memberDetails,memberList}.ts`

## User Scenarios & Testing *(mandatory)*

### User Story 1 - Keep the member list (Priority: P1)

An administrator with the member-editing permission creates members, finds them, edits every field and archives
members who leave, with undo; archived members can be found and reactivated.

**Why this priority**: every other feature (teams, events, fees) works on members.

**Independent Test**: create, search, edit, archive and reactivate one member through the API and the browser.

**Acceptance Scenarios**:

1. **Given** an editor, **When** they create a member, **Then** the member is listed, directory readers read them by name only and members without that right not at all, and every input error gets the same answer. Test: `apps/api/src/test/kotlin/org/openclub/api/members/MemberHttpRoutesTest.kt::aCreatedMemberIsListedAndReadByNameOnlyAndInputErrorsAreUniform`, `dev/auth-e2e/club-b-members.spec.js::members are created, searched, edited, archived and reactivated`
2. **Given** a member directory, **When** an editor searches, **Then** results are filtered and paginated with an opaque cursor bound to the account and search, and unlinked accounts are denied. Test: `apps/api/src/test/kotlin/org/openclub/api/members/MemberDirectoryTest.kt::filtersPaginatesAndDeniesUnlinkedAccounts`, `apps/api/src/test/kotlin/org/openclub/api/members/MemberPageCursorTest.kt::bindsOpaqueCursorToAccountAndSearchWithoutDisclosingName`, `apps/web/src/members.test.ts::builds a bounded, encoded search page with an optional cursor`
3. **Given** a member, **When** an editor replaces their details, **Then** every editable field changes and nothing else, and only if the editor read the current version. Test: `apps/api/src/test/kotlin/org/openclub/api/members/MemberReplaceAndReactivateHttpTest.kt::replacementChangesEveryEditableFieldAndNothingElse`, `apps/api/src/test/kotlin/org/openclub/api/members/MemberReplaceAndReactivateHttpTest.kt::aReplacementAppliesOnlyToTheVersionTheEditorRead`, `apps/web/src/memberDetails.test.ts::replaces with CSRF and JSON, and maps every outcome`
4. **Given** a member who signs in, **When** an editor archives them, **Then** their sign-in ends and their access is revoked in the same transaction. Test: `apps/api/src/test/kotlin/org/openclub/api/members/MemberArchiveTest.kt::archivesOrdinaryMembersEndingTheirSignInAndRevokesActiveAccessAtomically`
5. **Given** an archived member, **When** anyone looks at the lists, **Then** the member is gone from them, and nobody can archive themselves or archive twice. Test: `apps/api/src/test/kotlin/org/openclub/api/members/MemberHttpRoutesTest.kt::anArchivedMemberLeavesTheListsAndNobodyCanArchiveThemselvesOrTwice`, `apps/api/src/test/kotlin/org/openclub/api/members/MemberArchiveTest.kt::archivesOrdinaryMembersEndingTheirSignInAndRevokesActiveAccessAtomically`
6. **Given** an archive in progress, **When** the editor cancels it, **Then** the member stays active. Test: `dev/auth-e2e/club-b-members.spec.js::adult contacts are enforced by the server and an archive can be cancelled`
7. **Given** archived members, **When** an editor searches the archive and reactivates one, **Then** only the active status is restored, under the current field policy. Test: `apps/api/src/test/kotlin/org/openclub/api/members/MemberReplaceAndReactivateHttpTest.kt::reactivationRestoresOnlyActiveStatusAndRespectsCurrentPolicy`, `apps/api/src/test/kotlin/org/openclub/api/members/ArchivedMemberSearchHttpTest.kt::itListsOnlyArchivedMembersWithNamesAndArchiveTimeAndPagesThroughThem`, `apps/api/src/test/kotlin/org/openclub/api/members/ArchivedMemberSearchHttpTest.kt::aReactivatedMemberLeavesTheArchivedList`, `apps/web/src/members.test.ts::uses the archived path with the same query and cursor rules`

---

### User Story 2 - Field rules (Priority: P1)

Names, birth date and contacts follow fixed rules; an adult needs a contact, a child does not; the club may require a
player's gender.

**Why this priority**: wrong or missing data breaks contact, J+S and fees.

**Independent Test**: submit valid and invalid values and read the answers.

**Acceptance Scenarios**:

1. **Given** a name with spaces, **When** it is saved, **Then** it is trimmed and checked against the limits. Test: `apps/api/src/test/kotlin/org/openclub/api/members/MemberFieldValidationTest.kt::trimsAndValidatesNames`, `apps/api/src/test/kotlin/org/openclub/api/members/MemberFieldValidationTest.kt::trimsOptionalFieldsAndEnforcesExistingLimits`
2. **Given** a birth date outside the allowed range, **When** it is saved, **Then** it is refused. Test: `apps/api/src/test/kotlin/org/openclub/api/members/MemberFieldValidationTest.kt::validatesBirthDateBoundaries`
3. **Given** an adult without email, without phone or without both, **When** an editor saves, **Then** the server refuses it, and the browser shows that; a CSV row like that is reported (decision 122). Test: `apps/api/src/test/kotlin/org/openclub/api/members/MemberHttpRoutesTest.kt::anAdultNeedsBothEmailAndPhone`, `apps/api/src/test/kotlin/org/openclub/api/members/MemberCsvTest.kt::eachRowReportsItsProblemsWithoutStoppingTheOthers`, `dev/auth-e2e/club-b-members.spec.js::adult contacts are enforced by the server and an archive can be cancelled`, `apps/web/src/members.test.ts::omits empty optional contacts so the server applies the adult/minor rule`
4. **Given** a club that requires a player's gender, **When** a player is saved without one, **Then** it is refused, while the app never asks non-players for one (for them it stays optional) and the directory never shows it. Test: `apps/api/src/test/kotlin/org/openclub/api/members/MemberHttpRoutesTest.kt::aClubMayRequirePlayerGenderWhileItStaysOptionalForOthersAndOutOfTheDirectory`, `apps/web/src/members.test.ts::never sends gender for non-players`
5. **Given** a member without a sign-in, **When** they are created, **Then** this needs the explicit permission and the database field rules, and they need a birth date. Test: `apps/api/src/test/kotlin/org/openclub/api/members/MemberCreationTest.kt::accountlessCreationRequiresExplicitGrantAndDatabaseFieldPolicy`, `apps/api/src/test/kotlin/org/openclub/api/members/MemberSchemaTest.kt::onlyOneClubAndAccountlessMembersNeedBirthDates`

---

### User Story 3 - Details, private fields and access requests (Priority: P2)

Editors see every field; a member's private fields open only on request; everything stored about a member downloads as
JSON for an access request.

**Why this priority**: needed for data-protection requests and daily administration.

**Independent Test**: read details as editor, team manager and member; export one member.

**Acceptance Scenarios**:

1. **Given** an editor, **When** they read any member, archived ones included, **Then** they see every field and no contact read is logged. Test: `apps/api/src/test/kotlin/org/openclub/api/members/MemberDetailsAndErasureHttpTest.kt::anEditorReadsEveryFieldIncludingOfAnArchivedMemberWithoutAuditingAContactRead`, `apps/web/src/memberDetails.test.ts::keeps absent fields absent, so the view never invents a value`
2. **Given** a player's details page, **When** an editor opens it, **Then** private fields show only after a request, and the member exports as JSON. Test: `dev/auth-e2e/club-b-members.spec.js::a player\'s private fields show only on request and export as JSON`
3. **Given** a member, **When** an editor exports their data, **Then** the file holds the member's own stored data (since decision 117 also their notification settings and push devices, by service only), nothing about other people, the login or a push endpoint, and every export is logged. Test: `apps/api/src/test/kotlin/org/openclub/api/members/MemberExportTest.kt::theExportHoldsTheMembersOwnStoredDataAndNothingAboutOtherPeopleOrTheLogin`, `apps/api/src/test/kotlin/org/openclub/api/members/MemberExportHttpTest.kt::anEditorDownloadsTheCompleteExportWithoutLoginDetailsAndEveryExportIsAudited`
4. **Given** an archived member, **When** they are exported before erasure, **Then** the export works. Test: `apps/api/src/test/kotlin/org/openclub/api/members/MemberExportTest.kt::anArchivedMemberCanBeExportedBeforeErasure`
5. **Given** a member renamed in the public list, **When** others read it, **Then** they see only an initial. Test: `apps/api/src/test/kotlin/org/openclub/api/members/MemberHttpRoutesTest.kt::aRenamedMemberShowsOnlyAnInitialInThePublicList`, `apps/web/src/memberDetails.test.ts::switches the public listing at the read version and returns the new one`

---

### User Story 4 - CSV import and export (Priority: P2)

Editors export the active members as a CSV file for Excel and import new members, optionally into a team; the file is
checked before anything is created, and existing members are never changed.

**Why this priority**: lets a club move its existing list into OpenClub.

**Independent Test**: import a file with good and bad rows; export and read it back.

**Acceptance Scenarios**:

1. **Given** an Excel file in either separator, encoding or language, **When** it is imported, **Then** it is read. Test: `apps/api/src/test/kotlin/org/openclub/api/members/MemberCsvTest.kt::excelFilesInEitherSeparatorEncodingAndLanguageAreRead`
2. **Given** an import, **When** it is previewed, **Then** each row reports its own problems, and confirming creates only the new, valid rows. Test: `apps/api/src/test/kotlin/org/openclub/api/members/MemberCsvTest.kt::eachRowReportsItsProblemsWithoutStoppingTheOthers`, `apps/api/src/test/kotlin/org/openclub/api/members/MemberListHttpTest.kt::anImportIsPreviewedThenCreatesOnlyNewValidRows`
3. **Given** an unusable file, **When** it is imported, **Then** it is refused as a whole. Test: `apps/api/src/test/kotlin/org/openclub/api/members/MemberCsvTest.kt::theFileItselfMustBeUsable`
4. **Given** a team column, **When** the import runs, **Then** new members join that existing team. Test: `apps/api/src/test/kotlin/org/openclub/api/members/MemberListHttpTest.kt::aTeamColumnPutsNewMembersIntoAnExistingTeam`
5. **Given** an export, **When** an editor downloads it, **Then** formulas are neutralised, the file reads back unchanged, and every listed member is logged. Test: `apps/api/src/test/kotlin/org/openclub/api/members/MemberCsvTest.kt::theExportNeutralizesFormulasAndReadsBackUnchanged`, `apps/api/src/test/kotlin/org/openclub/api/members/MemberListHttpTest.kt::editorsExportTheActiveMembersAndEveryListedMemberIsAudited`

---

### User Story 5 - Erasure (Priority: P3)

An archived member is erased completely by an editor through the API or by the operator command (no button in the app,
owner decisions 27 and 123); the log keeps only the ID.

**Why this priority**: required on request and by the retention rules, but rare.

**Independent Test**: erase an archived member and look for any remaining data.

**Acceptance Scenarios**:

1. **Given** an archived member, **When** they are erased, **Then** nothing about them remains and the log keeps only the identifier. Test: `apps/api/src/test/kotlin/org/openclub/api/members/MemberErasureTest.kt::anAuthorizedEditorErasesAnArchivedMemberCompletelyAndTheEventKeepsOnlyTheIdentifier`, `apps/api/src/test/kotlin/org/openclub/api/members/MemberDetailsAndErasureHttpTest.kt::anEditorErasesAnArchivedMemberAndEveryOtherRefusalIsTheSame403`
2. **Given** the operator command, **When** it runs with valid input, **Then** it erases without an actor, and invalid input is refused before any connection. Test: `apps/api/src/test/kotlin/org/openclub/api/members/MemberErasureTest.kt::theOperatorPathErasesWithoutAnActor`, `apps/api/src/test/kotlin/org/openclub/api/members/MemberErasureTest.kt::operatorInputIsValidatedBeforeAnyConnection`
3. **Given** any reason to refuse an erasure, **When** it is attempted, **Then** the answer is the same and nothing changes. Test: `apps/api/src/test/kotlin/org/openclub/api/members/MemberErasureTest.kt::everyRefusalIsTheSameDeniedAndChangesNothing`

### Edge Cases

- A session whose write permission is revoked keeps reading and writes again once it is restored. Test: `apps/api/src/test/kotlin/org/openclub/api/members/MemberHttpRoutesTest.kt::aLiveSessionLosesARevokedWriteGrantKeepsReadingAndWritesAgainOnceItIsRestored`
- A revoked directory permission or identity denies every later request. Test: `apps/api/src/test/kotlin/org/openclub/api/members/MemberHttpRoutesTest.kt::aRevokedDirectoryGrantOrIdentityDeniesEverySubsequentRequest`
- Refusals come in a fixed order: session, then permission, then origin and CSRF, then body. Test: `apps/api/src/test/kotlin/org/openclub/api/members/MemberHttpRoutesTest.kt::aRequestIsRefusedForSessionThenRightThenOriginAndCsrfThenBody`, `apps/api/src/test/kotlin/org/openclub/api/members/MemberHttpInputAndEscalationTest.kt::malformedMemberRequestsFromCallersWithoutTheGrantAre403`
- A member search with a control character is refused. Test: `apps/api/src/test/kotlin/org/openclub/api/members/MemberHttpInputAndEscalationTest.kt::malformedMemberRequestsFromAnEditorAre400`
- Another site cannot make an editor's browser export or read details. Test: `apps/api/src/test/kotlin/org/openclub/api/members/MemberExportHttpTest.kt::anotherSiteCannotMakeAnEditorsBrowserExportOrReadDetails`

## Requirements *(mandatory)*

### Functional Requirements

- **FR-001**: Only members with the member-editing permission create, edit, archive, reactivate, import, export or erase members; the server checks this on every request. → US1-1, US3-1, EC-1, EC-2, EC-5
- **FR-002**: Archiving ends the member's sign-in and access atomically; archived members leave every list. → US1-4, US1-5, US1-6
- **FR-003**: An edit applies only to the version the editor read. → US1-3
- **FR-004**: Adults need both an email and a phone (decision 122); members without a sign-in need a birth date; a club may require a player's gender. → US2-3, US2-4, US2-5
- **FR-005**: The JSON export, by an editor through the API or by the operator command, holds the member's own stored data only, and every export is logged. → US3-3, US4-5, US3-2, US3-4
- **FR-006**: A CSV import is checked as a whole before anything is created and never changes existing members. → US4-2, US4-3, US4-1, US4-4
- **FR-007**: Erasure removes an archived member completely, through the API by a member with the member-editing permission or through the operator command, never through a button in the app (decision 123); the log keeps the identifier. → US5-1, US5-2, US5-3
- **FR-008**: Searching members needs the directory or member-editing permission; results are paged with an opaque cursor bound to the account and the search. → US1-2
- **FR-009**: Reactivation restores only the active status, under the field rules in force at that time. → US1-7
- **FR-010**: Names are trimmed and kept within their limits; a birth date outside the allowed range is refused, and so is a control character in a name or a search. → US2-1, US2-2, EC-4
- **FR-011**: A member's private details show only after an explicit request; a member renamed in the public list appears there with an initial only. → US3-2, US3-5
- **FR-012**: Refusals come in a fixed order (session, permission, origin and CSRF, body), so a refusal reveals nothing a previous check would hide. → EC-3

### Key Entities

- **Member**: name, birth date, role, contacts, optional gender and private fields, status (active or archived), version.
- **Audit event**: who read or exported which member's data, and when.

## Success Criteria *(mandatory)*

- **SC-001**: Every acceptance scenario above names at least one passing test (checked by `dev/check-spec-tests.py`).
