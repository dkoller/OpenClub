# Feature Specification: Teams and permissions

**Feature Branch**: `002-teams-and-permissions` (backwards spec; built before Spec Kit)

**Created**: 2026-12-16

**Status**: Implemented

**Input**: [features.md](../../docs/features.md), *Teams and permissions*. Describes the behaviour on `main` on 2026-12-16.

**Code**: `apps/api/src/main/kotlin/org/openclub/api/members/{CapabilityGrants,ClubCapabilityAccess,GrantHttpRoutes,MemberRoleHttpRoutes,MemberRoles,MemberAccess}.kt`, `apps/api/src/main/kotlin/org/openclub/api/teams/Team{Assignments,HttpRoutes,MemberDirectory,MemberHttpRoutes}.kt`, `apps/web/src/{GrantAdmin,RoleAdmin,TeamDirectory,TeamMembers}.tsx`, `apps/web/src/{grants,roles,teams,editorAccess}.ts`

## User Scenarios & Testing *(mandatory)*

### User Story 1 - Teams and assignments (Priority: P1)

The club administration creates, renames and deletes teams and assigns members; a coach who runs only some teams adds
members who are in no team yet or in one of their teams.

**Why this priority**: events, answers and statistics all hang on teams.

**Independent Test**: create a team, assign a member, rename and delete it.

**Acceptance Scenarios**:

1. **Given** an administrator, **When** they create a team and assign a member, **Then** the roster shows the member, and an older answer never overwrites a newer one. Test: `dev/auth-e2e/club-e-teams-events.spec.js::a team is created and a member assigned, with stale answers never winning`, `apps/api/src/test/kotlin/org/openclub/api/teams/TeamAssignmentsTest.kt::teamsAreLocalAndEveryOperationChecksExplicitCapability`
2. **Given** a team, **When** it is renamed or deleted (by typing its name), **Then** the change holds and a failed list load recovers. Test: `dev/auth-e2e/club-e-teams-events.spec.js::a team is renamed, a failed list recovers, and a team is deleted by name`, `apps/web/src/teams.test.ts::sends rename and confirmed delete with CSRF and the expected bodies`
3. **Given** two requests assigning the same member at once, **When** both run, **Then** exactly one assignment exists. Test: `apps/api/src/test/kotlin/org/openclub/api/teams/TeamAssignmentsTest.kt::competingAssignmentInsertionsCreateExactlyOneRelationship`
4. **Given** a coach of some teams, **When** they add a member, **Then** only members in no team or in one of their teams can be added. Test: `apps/api/src/test/kotlin/org/openclub/api/teams/TeamAddingScopeTest.kt::aTeamCoachAddsOnlyFreeMembersOrMembersOfTheirOwnTeams`
5. **Given** a new season, **When** a coach moves or copies up to 200 members into another team, **Then** it works only where they manage both teams. Test: `apps/api/src/test/kotlin/org/openclub/api/teams/TeamBulkAssignmentHttpTest.kt::aCoachMovesATeamIntoTheNextAndOnlyWhereTheyManageBoth`, `apps/web/src/teams.test.ts::sends the members and the other team, and reads the counts strictly`
6. **Given** a roster, **When** it is read, **Then** the reader needs both directory and team rights for every page. Test: `apps/api/src/test/kotlin/org/openclub/api/teams/TeamMemberDirectoryTest.kt::requiresBothDirectoryAndTeamRightsForEachBoundedPage`, `apps/api/src/test/kotlin/org/openclub/api/teams/TeamMemberHttpRoutesTest.kt::rosterRequiresDualVisibilityAndAssignmentsRequireLiveTeamManagement`, `apps/web/src/teams.test.ts::reads a whole roster page after page`

---

### User Story 2 - Roles with last-administrator protection (Priority: P1)

A permission manager changes members' roles; the club always keeps at least one administrator and one permission
manager, even when two of them demote each other at the same time.

**Why this priority**: losing the last administrator locks the club out.

**Independent Test**: change roles, then try to remove the last administrator.

**Acceptance Scenarios**:

1. **Given** a permission manager, **When** they change a role, **Then** it needs an active verified manager and never removes the last administrator. Test: `apps/api/src/test/kotlin/org/openclub/api/members/MemberRoleHttpRoutesTest.kt::roleAdministrationRequiresActiveVerifiedManagerAndPreservesLastAdmin`, `apps/api/src/test/kotlin/org/openclub/api/members/MemberRolesTest.kt::roleTransitionsPreserveAdminAndPermissionManager`
2. **Given** two administrators demoting each other at once, **When** both run, **Then** an administrator and a permission manager remain. Test: `apps/api/src/test/kotlin/org/openclub/api/members/MemberRolesTest.kt::concurrentReciprocalDemotionsKeepAnAdministratorAndPermissionManager`
3. **Given** a search for members, **When** a role is changed, **Then** it applies to the latest searched member only. Test: `dev/auth-e2e/club-d-roles.spec.js::a role is changed for the latest searched member only`, `apps/web/src/roles.test.ts::lets only the latest of two overlapping role reads take effect`

---

### User Story 3 - Club- or team-scoped permissions (Priority: P1)

A permission manager grants and revokes permissions for the whole club or for one team; a revoked permission stops
working at once.

**Why this priority**: coaches and the board need exactly the rights for their task.

**Independent Test**: grant a team permission, use it, revoke it.

**Acceptance Scenarios**:

1. **Given** a verified permission manager, **When** they grant and revoke, **Then** session, CSRF and scope are checked, and nobody grants themselves more or removes the last manager. Test: `apps/api/src/test/kotlin/org/openclub/api/members/GrantHttpRoutesTest.kt::verifiedManagerDelegatesAndRevokesWithSessionCsrfAndScopeGuards`, `apps/api/src/test/kotlin/org/openclub/api/members/CapabilityGrantsTest.kt::permissionManagerCanGrantAndRevokeWithoutSelfEscalationOrLastManagerRemoval`
2. **Given** two managers revoking each other at once, **When** both run, **Then** exactly one keeps the right. Test: `apps/api/src/test/kotlin/org/openclub/api/members/ConcurrentLastManagerHttpTest.kt::twoManagersRevokingEachOthersGrantLeaveExactlyOne`, `apps/api/src/test/kotlin/org/openclub/api/members/CapabilityGrantsTest.kt::competingManagersCannotRevokeEachOtherAndLeaveNobodyAuthorized`
3. **Given** a team-scoped permission, **When** the holder reads teams or assigns members, **Then** only that team is reachable, and a revocation applies immediately. Test: `apps/api/src/test/kotlin/org/openclub/api/teams/TeamScopedGrantsTest.kt::scopedGrantRestrictsTeamReadsAndAssignmentsAndRevokesImmediately`, `apps/web/src/grants.test.ts::offers only team capabilities at team scope`
4. **Given** the browser, **When** a permission is granted and revoked, **Then** stale lookups never win and a denied write hides the editor. Test: `dev/auth-e2e/club-g-permissions.spec.js::a permission is granted and revoked, and stale lookups never win`, `dev/auth-e2e/club-g-permissions.spec.js::a failed permission start recovers, and a denied write hides the editor`
5. **Given** an administrator without permissions, **When** they sign in, **Then** they see nothing private, and a team permission shows one team. Test: `dev/auth-e2e/club-i-authorization.spec.js::an administrator without grants sees nothing private, a team grant shows one team`
6. **Given** role and permission changes, **When** they change something, **Then** they are logged, and only then. Test: `apps/api/src/test/kotlin/org/openclub/api/members/AuditEventsTest.kt::roleAndGrantChangesAreAuditedOnlyWhenTheyChangeSomething`
7. **Given** the permission list, **When** it is shown, **Then** every permission is named in plain words in all four languages. Test: `apps/web/src/grants.test.ts::names every permission in plain words in every language`

---

### User Story 4 - Team managers read their team's contacts (Priority: P2)

Team managers read the contacts of their own team's active members and, for a child, the child's own contacts if stored
and its guardians' contacts (decision 124); every such read is logged. Member editors read
members under their own permission (001), which logs exports but not opening the details.

**Why this priority**: coaches must reach players and parents; contacts stay limited (ADR-0007).

**Independent Test**: read contacts as a team manager inside and outside their team.

**Acceptance Scenarios**:

1. **Given** a team manager, **When** they read members, **Then** they see contacts only of active members of their teams, and each read is logged. Test: `apps/api/src/test/kotlin/org/openclub/api/members/MemberDetailsAndErasureHttpTest.kt::aTeamManagerReadsOnlyContactsOfActiveMembersOfTheirTeamsAndEachReadIsAudited`
2. **Given** a child in their team, **When** the coach reads it, **Then** they see the child's own contacts if stored and also the guardians' contacts, and each read is logged. Test: `apps/api/src/test/kotlin/org/openclub/api/members/MemberDetailsAndErasureHttpTest.kt::aChildsCoachAlsoReadsTheGuardiansContactsAndEachIsAudited`

### Edge Cases

- A permission waiting on an archival lock cannot reactivate the member. Test: `apps/api/src/test/kotlin/org/openclub/api/members/ArchivedMemberConcurrencyTest.kt::aGrantWaitingOnAnArchivalRowLockCannotReactivateTheMember`
- Two identical grant requests at once create one row and do not deadlock. Test: `apps/api/src/test/kotlin/org/openclub/api/members/CapabilityGrantsTest.kt::concurrentGrantRequestsCreateOneRowAndDoNotDeadlock`
- Escalation attempts and unknown targets are 403; input is validated only after authorization. Test: `apps/api/src/test/kotlin/org/openclub/api/members/GrantHttpInputAndEscalationTest.kt::escalationAndUnknownTargetsAre403`, `apps/api/src/test/kotlin/org/openclub/api/teams/TeamHttpInputAndEscalationTest.kt::assignmentRoutesValidateInputOnlyAfterAuthorization`
- A team name with a control character or line break is refused. Test: `apps/api/src/test/kotlin/org/openclub/api/teams/TeamHttpInputAndEscalationTest.kt::malformedTeamRequestsFromAManagerAre400`
- A new or renamed team whose name another team already has, ignoring case, is refused with 409. Test: `apps/api/src/test/kotlin/org/openclub/api/teams/TeamHttpRoutesTest.kt::teamDirectoryRequiresVerifiedGrantAndLimitsScopedVisibility`
- Revoked directory access hides an open roster in the browser. Test: `dev/auth-e2e/club-e-teams-events.spec.js::revoked member-directory access hides an open roster`

## Requirements *(mandatory)*

### Functional Requirements

- **FR-001**: Team management and assignments require an explicit club- or team-scoped permission, checked on the server on every request. → US1-4, US1-6, US3-3, EC-3, US1-1, US1-2, US1-3, EC-4
- **FR-002**: The club always keeps at least one administrator and one permission manager, also under concurrent changes. → US2-1, US2-2
- **FR-003**: Nobody grants themselves a permission they do not hold; revocation applies immediately to live sessions. → US3-1, US3-2, US3-3, EC-1, EC-2
- **FR-004**: Team managers read contacts only of active members of their teams, children included, and of those children's guardians; every read made with this permission is logged. → US4-1, US4-2
- **FR-005**: Moving or copying members between teams handles at most 200 members and needs management of both teams. → US1-5
- **FR-006**: The browser never applies a stale answer: an older lookup or search never overwrites a newer one, and a denied write hides the editor. → US2-3, US3-4, EC-6
- **FR-007**: The administrator role alone grants nothing private; each area needs its explicit permission. → US3-5
- **FR-008**: Role and permission changes are logged, and only when something actually changed. → US3-6
- **FR-009**: Every permission is named in plain words in all four languages. → US3-7
- **FR-010**: Team names are unique, ignoring case. → EC-5

### Key Entities

- **Team**, **Team assignment** (member ↔ team), **Role** (member, administrator, permission manager …), **Capability grant** (permission, club or team scope).

## Success Criteria *(mandatory)*

- **SC-001**: Every acceptance scenario above names at least one passing test (checked by `dev/check-spec-tests.py`).
