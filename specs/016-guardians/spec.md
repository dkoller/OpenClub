# Feature Specification: Guardians

**Feature Branch**: `016-guardians` (backwards spec; built before Spec Kit)

**Created**: 2026-12-16

**Status**: Implemented

**Input**: [features.md](../../docs/features.md), *Guardians*; [guardian-design.md](../../docs/security/guardian-design.md). Describes the behaviour on `main` on 2026-12-16.

**Code**: `apps/api/src/main/kotlin/org/openclub/api/members/{GuardianHttpRoutes,MemberGuardianships}.kt`, `apps/web/src/{GuardianAdmin,MyDependents}.tsx`, `apps/web/src/guardians.ts`

## User Scenarios & Testing *(mandatory)*

### User Story 1 - Record guardians (Priority: P1)

An administrator records up to two guardians for a minor, directly, through an invitation that names the child, or by
accepting a child's application; editors see minors without a guardian.

**Why this priority**: parents act for their children everywhere in the app.

**Independent Test**: add a guardian, list, remove.

**Acceptance Scenarios**:

1. **Given** an editor, **When** they add, list and remove guardians, **Then** the rules hold (at most two, minors only; a guardian is an active adult member with a sign-in and never the child itself; any other existing member, or a guardian already recorded, is a conflict) and every change is logged; removing a guardian who is not recorded answers success and logs nothing. Test: `apps/api/src/test/kotlin/org/openclub/api/members/GuardianHttpTest.kt::editorsAddListAndRemoveGuardiansWithinTheRulesAndEveryChangeIsAudited`, `apps/web/src/guardians.test.ts::adds and removes with CSRF and maps every outcome`
2. **Given** minors without a guardian, **When** editors look, **Then** they see them and nobody else does. Test: `apps/api/src/test/kotlin/org/openclub/api/members/GuardianHttpTest.kt::editorsSeeMinorsWithoutAGuardianAndNobodyElseDoes`
3. **Given** an invitation that names a child, **When** it is accepted, **Then** the invitee becomes guardian. Test: `apps/api/src/test/kotlin/org/openclub/api/members/InvitationJourneyHttpTest.kt::anInvitationGoesOutByEmailAndMakesTheInviteeAGuardian`

---

### User Story 2 - My children (Priority: P1)

A guardian sees *My children* with the child's details and updates the child's email and phone.

**Why this priority**: parents are the largest group of users.

**Independent Test**: sign in as a guardian and change the child's phone.

**Acceptance Scenarios**:

1. **Given** a guardian, **When** they open *My children*, **Then** they see only their own minors and may replace only their contacts, and each read of a child's details and each change is logged; a child's details are never answered to a request the browser says another site started (a `Sec-Fetch-Site` other than `same-origin` or `none` answers the same 403 and is not logged). Test: `apps/api/src/test/kotlin/org/openclub/api/members/GuardianHttpTest.kt::aGuardianSeesOnlyTheirOwnMinorsAndMayReplaceOnlyTheirContacts`, `apps/web/src/guardians.test.ts::reads my dependents strictly and replaces only their contacts`
2. **Given** the browser, **When** a guardian is added, **Then** they read and edit the child, and lose access when removed. Test: `dev/auth-e2e/club-c-guardians-settings.spec.js::a guardian is added, reads and edits the child, and loses access when removed`

---

### User Story 3 - Access ends automatically (Priority: P1)

Guardian access ends at the club's adult age, on archive, on unlink and with a revoked identity, and nothing revives it.

**Why this priority**: an adult's data must not stay readable by their parents.

**Independent Test**: let a child reach the adult age and read as the guardian.

**Acceptance Scenarios**:

1. **Given** a guardianship, **When** the child reaches the adult age (on their birthday, with no change to their record), is archived, unlinked or the identity is revoked, **Then** access ends. Test: `apps/api/src/test/kotlin/org/openclub/api/members/GuardianHttpTest.kt::accessEndsAtTheAdultAgeOnArchiveOnUnlinkAndWithARevokedIdentity`
2. **Given** an ended guardianship, **When** a birth date is corrected, the adult age changes or the account is rebound, **Then** it does not come back. Test: `apps/api/src/test/kotlin/org/openclub/api/members/GuardianHttpTest.kt::aCorrectedBirthDateAChangedAdultAgeOrARebindNeverReviveAGuardianship`

## Requirements *(mandatory)*

### Functional Requirements

- **FR-001**: A minor has at most two guardians, each an active adult member with a sign-in and never the child itself; only editors record them; every change is logged. → US1-1, US1-2
- **FR-002**: Guardians read their minors' details and change only their contacts; each read of a child's details and each change is logged. → US2-1, US2-2
- **FR-003**: Guardian access ends at the adult age (13 to 25, default 18, set as in 017 US2-1), on archive, unlink or revoked identity, and is never revived. → US3-1, US3-2
- **FR-004**: Accepting an invitation that names a child makes the invitee that child's guardian. → US1-3

### Key Entities

- **Guardianship** (minor ↔ guardian member, since, attested by).

## Success Criteria *(mandatory)*

- **SC-001**: Every acceptance scenario above names at least one passing test (checked by `dev/check-spec-tests.py`).
