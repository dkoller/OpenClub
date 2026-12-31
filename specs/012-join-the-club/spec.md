# Feature Specification: Join the club

**Feature Branch**: `012-join-the-club` (backwards spec; built before Spec Kit)

**Created**: 2026-12-16

**Status**: Implemented

**Input**: [features.md](../../docs/features.md), *Join the club*. Describes the behaviour on `main` on 2026-12-16.

**Code**: `apps/api/src/main/kotlin/org/openclub/api/join/*.kt`, `apps/web/src/{JoinForm,JoinRequestsAdmin}.tsx`, `apps/web/src/joinRequests.ts`

## User Scenarios & Testing *(mandatory)*

### User Story 1 - Apply through the public form (Priority: P2)

An optional public form for adults and parents, closed until an editor opens it; also offered to people who signed in
but are not members yet.

**Why this priority**: new members find the club without paper forms.

**Independent Test**: open the form, apply as a visitor, decline.

**Acceptance Scenarios**:

1. **Given** a new club, **When** a visitor opens the form, **Then** it is closed until an editor opens it. Test: `apps/api/src/test/kotlin/org/openclub/api/join/JoinRequestHttpTest.kt::theFormIsClosedUntilAnEditorOpensIt`
2. **Given** an open form, **When** a visitor applies, **Then** the input is validated and limited (the exact Origin; the privacy notice accepted; an adult applies for themselves only from the birthday of the club's adult age on, a child is under it and the parent has reached it; a wished team that exists; an optional message of at most 500 characters with no control character but newlines; at most 5 submissions per client address, the last X-Forwarded-For entry, per hour, then 429; at most 200 open applications, then 409 `full`), and the answer reveals nothing about existing members. Test: `apps/api/src/test/kotlin/org/openclub/api/join/JoinRequestHttpTest.kt::thePublicFormValidatesAndLimitsWithoutRevealingAnything`, `apps/api/src/test/kotlin/org/openclub/api/join/JoinRequestHttpTest.kt::theMessageAndTheAdultAgeHoldToTheLimit`, `apps/api/src/test/kotlin/org/openclub/api/join/JoinRequestHttpTest.kt::atMost200ApplicationsAreOpenAtOnce`, `apps/web/src/joinRequests.test.ts::submits with the privacy flag and an empty honeypot, and maps every outcome`
3. **Given** a person who signed in but is not a member, **When** they open the app while the form is open, **Then** the join form is offered to them. Test: `dev/auth-e2e/club-z2-invitation.spec.js::a person who signs in but is not a member is offered the open join form`
4. **Given** an open form, **When** a visitor opens it without signing in, **Then** it lists the club's teams to wish for, by ID and name only; a closed form lists none. Test: `apps/api/src/test/kotlin/org/openclub/api/join/JoinRequestHttpTest.kt::theFormIsClosedUntilAnEditorOpensIt`

---

### User Story 2 - Accept or decline (Priority: P2)

Editors accept or decline applications. Accepting creates the member, assigns the wished team and, when the club sends
email, invites them; for a child the parent is found by email or created from the parent's birth date and becomes
guardian, and the list says who would become guardian. A child whose parent is not known is not accepted.

**Why this priority**: turns an application into a member without retyping.

**Independent Test**: accept an adult and a child application.

**Acceptance Scenarios**:

1. **Given** applications, **When** an editor accepts or declines, **Then** the member is created (in the wished team, if it still exists) or the application is removed. Test: `apps/api/src/test/kotlin/org/openclub/api/join/JoinRequestHttpTest.kt::editorsAcceptOrDeclineRequests`, `apps/web/src/joinRequests.test.ts::handles the switch, the list, accepting and declining for editors`, `dev/auth-e2e/club-f-administration.spec.js::the join form opens, a visitor applies and the application is declined`
2. **Given** a child's application, **When** it is accepted, **Then** the parent is found or created and becomes guardian (at once when they sign in, otherwise by accepting the invitation), and the list showed who would become guardian. Test: `apps/api/src/test/kotlin/org/openclub/api/members/InvitationJourneyHttpTest.kt::aChildsJoinRequestCreatesAndInvitesTheParent`, `apps/api/src/test/kotlin/org/openclub/api/members/InvitationJourneyHttpTest.kt::theApplicationsListShowsWhoWouldBecomeTheGuardian`
3. **Given** a child's application whose parent is not known (several members share the address, or none does and the parent's birth date is missing), **When** an editor accepts it, **Then** it is refused (409 `parent_ambiguous` or `parent_missing`) and nothing is created; a new application without the parent's birth date is refused. Test: `apps/api/src/test/kotlin/org/openclub/api/join/JoinRequestHttpTest.kt::aChildIsAcceptedOnlyWithAKnownParent`, `apps/api/src/test/kotlin/org/openclub/api/join/JoinRequestHttpTest.kt::thePublicFormValidatesAndLimitsWithoutRevealingAnything`, `apps/web/src/joinRequests.test.ts::handles the switch, the list, accepting and declining for editors`
4. **Given** an application a database rule refuses on accepting (for example a child who has come of age meanwhile), **When** an editor accepts it, **Then** it is refused (409 `rejected`), nothing is created and the application stays. Test: `apps/api/src/test/kotlin/org/openclub/api/join/JoinRequestHttpTest.kt::anAcceptanceADatabaseRuleRefusesCreatesNothing`, `apps/web/src/joinRequests.test.ts::handles the switch, the list, accepting and declining for editors`
5. **Given** a parent with an open invitation, **When** their child's application is accepted, **Then** the child is added to that invitation, attested by the accepting editor, and the parent becomes guardian on accepting it. Test: `apps/api/src/test/kotlin/org/openclub/api/members/InvitationJourneyHttpTest.kt::aChildAddedByAnApplicationIsAttestedByTheEditorWhoAcceptedIt`

### Edge Cases

- The rate limiter forgets after its window (one hour) and stays bounded when flooded: a key longer than 64 characters is refused. Test: `apps/api/src/test/kotlin/org/openclub/api/join/JoinRequestHttpTest.kt::theLimiterForgetsAfterTheWindow`, `apps/api/src/test/kotlin/org/openclub/api/join/JoinRequestHttpTest.kt::theLimiterRefusesLongKeysAndStaysBoundedWhenFlooded`

## Requirements *(mandatory)*

### Functional Requirements

- **FR-001**: The public form is off by default; only editors open it and decide on applications. → US1-1, US2-1
- **FR-002**: The public form needs the exact Origin, is rate-limited (5 per client address per hour, counted in memory from the address the bundled proxy forwards), has a honeypot and never reveals whether someone is a member. An adult applies for themselves, a parent of adult age for a child under it; at most 200 applications are open at once, then the form answers 409 `full`. → US1-2, EC-1
- **FR-003**: A child is accepted only with a known parent: the one active adult member with the address, or a new member from the parent's birth date, which a child's application must give. That parent becomes guardian, at once when they sign in, otherwise by accepting the invitation (OpenAPI 1.52.0, decision 118); a child is added to the parent's open invitation if there is one. A refused acceptance creates nothing. → US2-2, US2-3, US2-4, US2-5
- **FR-004**: A person who signed in but is not a member is offered the open join form. → US1-3
- **FR-005**: While open, the public form lists the teams (ID and name only) to wish for, and accepting assigns the wished team. → US1-4, US2-1

### Key Entities

- **Join request** (applicant, optional child, consent), **Join setting** (open or closed).

## Success Criteria *(mandatory)*

- **SC-001**: Every acceptance scenario above names at least one passing test (checked by `dev/check-spec-tests.py`).
