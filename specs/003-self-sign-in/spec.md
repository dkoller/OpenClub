# Feature Specification: Self sign-in and invitations

**Feature Branch**: `003-self-sign-in` (backwards spec; built before Spec Kit)

**Created**: 2026-12-16

**Status**: Implemented

**Input**: [features.md](../../docs/features.md), *Self sign-in*; design in
[invitation-linking-design.md](../../docs/security/invitation-linking-design.md). Describes `main` on 2026-12-16.

**Code**: `apps/api/src/main/kotlin/org/openclub/api/members/{MemberInvitationHttpRoutes,MemberRouteChecks,MemberInvitations,InvitationMail,MemberAccountLink}.kt`, `apps/web/src/{AcceptInvitation,InvitationAdmin}.tsx`, `apps/web/src/invitations.ts`

## User Scenarios & Testing *(mandatory)*

### User Story 1 - Register and accept an invitation (Priority: P1)

A person registers at the club's sign-in service, then accepts a one-time invitation that links their sign-in to their
member record. Signing in alone grants nothing.

**Why this priority**: members must be able to sign in themselves for the pilot (ADR-0008).

**Independent Test**: register a new account, accept an invitation, see the club.

**Acceptance Scenarios**:

1. **Given** the club's sign-in service sends email, **When** a new person registers on the sign-in page, **Then** they receive the email that sets their password. Test: `dev/auth-e2e/rauthy-registration.spec.js::Rauthy: a new person registers on the sign-in page and receives the email that sets the password`
2. **Given** a verified sign-in without an invitation, **When** the person signs in, **Then** they get a session but no club permissions. Test: `dev/auth-e2e/rauthy-login.spec.js::Rauthy password login creates a verified OpenClub session without club permissions`, `dev/auth-e2e/club-setup.spec.js::real frontend shows session, membership denial, language and logout states`
3. **Given** an invitation, **When** a second account accepts it, **Then** the account is linked, gains nothing beyond the member's own rights, and the invitation works once. Test: `apps/api/src/test/kotlin/org/openclub/api/members/MemberInvitationsTest.kt::acceptingLinksTheAccountGrantsNothingAndWorksOnce`, `dev/auth-e2e/club-z2-invitation.spec.js::an administrator invites a member, a second synthetic user accepts, and unlinking ends that session`, `dev/auth-e2e/rauthy-invitation.spec.js::Rauthy: an administrator invites a member, a second Rauthy user accepts, and unlinking ends that session`
4. **Given** an invitation link or code, **When** it is pasted, **Then** a bare code or a full link is accepted and trimmed, and the secret stays in the URL fragment. Test: `apps/web/src/AcceptInvitation.test.ts::accepts a bare code or a full link and trims`, `apps/web/src/invitations.test.ts::encodes member ids and keeps the secret in the fragment`
5. **Given** any reason to refuse an acceptance, **When** it fails, **Then** every failure looks the same and nothing changes. Test: `apps/api/src/test/kotlin/org/openclub/api/members/MemberInvitationsTest.kt::everyReasonToRefuseIsTheSameRefusalAndChangesNothing`, `apps/api/src/test/kotlin/org/openclub/api/members/MemberInvitationHttpTest.kt::theWholeFlowWorksThroughRealSessionsAndEveryAcceptFailureLooksTheSame`, `apps/web/src/invitations.test.ts::accepts with the secret in the body and maps every failure generically`
6. **Given** two accounts racing one secret, **When** both accept, **Then** exactly one wins. Test: `apps/api/src/test/kotlin/org/openclub/api/members/MemberInvitationsTest.kt::twoAccountsRacingOneSecretHaveExactlyOneWinner`

---

### User Story 2 - Invite members (Priority: P1)

An editor invites one member or everyone without a sign-in at once, by email or as a link; only active, unlinked,
adult ordinary members can be invited.

**Why this priority**: the club brings its members in this way.

**Independent Test**: invite one member and everyone; check who receives an invitation.

**Acceptance Scenarios**:

1. **Given** an editor, **When** they create an invitation, **Then** it needs the member-editing permission and an eligible member, and the invitation stores only a hash of the secret. Test: `apps/api/src/test/kotlin/org/openclub/api/members/MemberInvitationsTest.kt::creatingNeedsEditMembersAndAnEligibleMemberAndStoresOnlyTheHash`, `apps/web/src/invitations.test.ts::creates an invitation with CSRF and maps outcomes`
2. **Given** members of every kind, **When** an editor invites, **Then** only active, unlinked, adult ordinary members are invitable. Test: `apps/api/src/test/kotlin/org/openclub/api/members/MemberInvitationsTest.kt::onlyActiveUnlinkedAdultOrdinaryMembersCanBeInvited`
3. **Given** everyone without a sign-in, **When** the editor invites them all by email, **Then** each is invited once. Test: `apps/api/src/test/kotlin/org/openclub/api/members/InvitationJourneyHttpTest.kt::everyoneWhoCanBeInvitedIsInvitedOnce`, `apps/web/src/invitations.test.ts::invites everyone by email and reads the counts strictly`
4. **Given** a club that does not send email, **When** an editor sends an invitation by email, **Then** it is refused. Test: `apps/api/src/test/kotlin/org/openclub/api/members/InvitationJourneyHttpTest.kt::sendingByEmailNeedsAClubThatSendsEmail`
5. **Given** an expired invitation, **When** a new one is created, **Then** the old one is retired. Test: `apps/api/src/test/kotlin/org/openclub/api/members/MemberInvitationsTest.kt::anExpiredInvitationIsRetiredWhenANewOneIsCreated`
6. **Given** a revoked invitation whose email is still waiting, **When** the mail is sent, **Then** it is not sent. Test: `apps/api/src/test/kotlin/org/openclub/api/members/InvitationJourneyHttpTest.kt::aRevokedInvitationsWaitingEmailIsNotSent`
7. **Given** an open invitation, **When** an editor revokes it, **Then** it is logged only if something was open. Test: `apps/api/src/test/kotlin/org/openclub/api/members/MemberInvitationsTest.kt::revokingIsAuditedOnlyWhenSomethingWasOpenAndNeedsEditMembers`
8. **Given** an invitation sent by email, **When** the mail waits in the queue, **Then** its text holds the full link, and the text is cleared once the mail is sent or given up; an unsent mail is deleted after 2 days. Test: `apps/api/src/test/kotlin/org/openclub/api/members/InvitationJourneyHttpTest.kt::anInvitationGoesOutByEmailAndMakesTheInviteeAGuardian`, `apps/api/src/test/kotlin/org/openclub/api/notifications/NotificationDeliveryTest.kt::theOutboxSendsRetriesSkipsAndCleansUp`

---

### User Story 3 - Invitations that name children (Priority: P2)

An invitation can name a parent's children; on acceptance they are linked to the parent as guardian.

**Why this priority**: parents are the largest group of users.

**Independent Test**: invite a parent naming a child, accept, see the child under *Family*.

**Acceptance Scenarios**:

1. **Given** an invitation naming a child, **When** it goes out by email and is accepted, **Then** the invitee becomes the child's guardian. Test: `apps/api/src/test/kotlin/org/openclub/api/members/InvitationJourneyHttpTest.kt::anInvitationGoesOutByEmailAndMakesTheInviteeAGuardian`
2. **Given** an editor who lost the right after naming children, **When** the invitation is accepted, **Then** the children are not linked. Test: `apps/api/src/test/kotlin/org/openclub/api/members/InvitationJourneyHttpTest.kt::childrenNamedByAnEditorWhoLostTheRightAreNotLinked`
3. **Given** a child's application, **When** it is accepted, **Then** the parent is created and invited, the applications list shows who would become guardian, and the accepting editor attests the child. Test: `apps/api/src/test/kotlin/org/openclub/api/members/InvitationJourneyHttpTest.kt::aChildsJoinRequestCreatesAndInvitesTheParent`, `apps/api/src/test/kotlin/org/openclub/api/members/InvitationJourneyHttpTest.kt::theApplicationsListShowsWhoWouldBecomeTheGuardian`, `apps/api/src/test/kotlin/org/openclub/api/members/InvitationJourneyHttpTest.kt::aChildAddedByAnApplicationIsAttestedByTheEditorWhoAcceptedIt`

---

### User Story 4 - Unlinking (Priority: P2)

An administrator unlinks a sign-in from a member; the session ends at once and the rights are cleared.

**Why this priority**: a wrong link must be undone immediately.

**Independent Test**: unlink a signed-in member and use their old session.

**Acceptance Scenarios**:

1. **Given** a linked member, **When** an administrator unlinks them, **Then** it needs an administrator, ends their sessions and clears their rights. Test: `apps/api/src/test/kotlin/org/openclub/api/members/MemberInvitationsTest.kt::unlinkingNeedsAnAdminManagerEndsSessionsAndClearsRights`, `apps/web/src/invitations.test.ts::revokes and unlinks with CSRF and maps outcomes`
2. **Given** a member with an open invitation, **When** the member is removed, **Then** the invitation goes with them. Test: `apps/api/src/test/kotlin/org/openclub/api/members/MemberInvitationsTest.kt::anInvitationDiesWithItsMember`

### Edge Cases

- Acceptance is rate-limited with Retry-After before any database work. Test: `apps/api/src/test/kotlin/org/openclub/api/members/MemberInvitationHttpTest.kt::acceptanceIsRateLimitedWithRetryAfterBeforeAnyDatabaseWork`
- The order of answers is session, then origin and CSRF, then permission, then validation. Test: `apps/api/src/test/kotlin/org/openclub/api/members/MemberInvitationHttpTest.kt::theOrderOfAnswersIsSessionThenOriginAndCsrfThenCapabilityThenValidation`
- Anything else than a code or link is rejected in the form. Test: `apps/web/src/AcceptInvitation.test.ts::rejects anything else`
- Email OTP and passkeys work at the sign-in service. Test: `dev/auth-e2e/rauthy-otp.spec.js::Rauthy registers email OTP and verifies password plus delivered OTP before OpenClub session`, `dev/auth-e2e/rauthy-passkey.spec.js::Rauthy account can enroll a passkey and use it for OpenClub sign-in`

## Requirements *(mandatory)*

### Functional Requirements

- **FR-001**: A verified sign-in grants no club permission until an invitation links it to a member; a sign-in already linked to a member cannot accept another member's invitation (one sign-in, one member). → US1-2, US1-3, US1-5
- **FR-002**: An invitation is single-use; its record holds only a hash; every refusal looks the same. An emailed invitation's text, with the full link, waits in the mail queue, at most 2 days, until it is sent, given up or revoked, and is then cleared or deleted; an encrypted backup taken meanwhile keeps it until the backup expires (decision 126). → US1-5, US1-6, US2-1, US2-5, US2-6, US2-8, US4-2
- **FR-003**: Only active, unlinked, adult ordinary members are invitable; email invitations need a club that sends email. → US2-2, US2-4, US2-3
- **FR-004**: Children named in an invitation are linked on acceptance only if the naming editor still holds the right. → US3-1, US3-2, US3-3
- **FR-005**: Unlinking ends the account's sessions at once and clears its rights. → US4-1
- **FR-006**: Members create their own sign-in at the club's sign-in service, which confirms the email and offers email OTP and passkeys. → US1-1, EC-4
- **FR-007**: The app accepts a bare code or a full link and keeps the secret out of the page address; anything else is refused in the form. → US1-4, EC-3
- **FR-008**: Revoking an invitation is logged only when one was open. → US2-7
- **FR-009**: Accepting is rate-limited, and refusals come in a fixed order (session, origin and CSRF, permission, validation). → EC-1, EC-2

### Key Entities

- **Account** (verified identity at the sign-in service), **Invitation** (member, hashed secret, expiry, named children), **Guardian link**.

## Success Criteria *(mandatory)*

- **SC-001**: Every acceptance scenario above names at least one passing test (checked by `dev/check-spec-tests.py`).
