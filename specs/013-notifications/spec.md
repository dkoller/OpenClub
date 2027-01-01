# Feature Specification: Email and push notifications

**Feature Branch**: `013-notifications` (backwards spec; built before Spec Kit)

**Created**: 2026-12-16

**Status**: Implemented

**Input**: [features.md](../../docs/features.md), *Email and push notifications*. Describes the behaviour on `main` on 2026-12-16.

**Code**: `apps/api/src/main/kotlin/org/openclub/api/notifications/*.kt`, `apps/api/src/main/kotlin/org/openclub/api/teams/AnswerReminders.kt`, `apps/web/src/{NotificationSettings,PushSettings}.tsx`, `apps/web/src/{notifications,push,emailFailures}.ts`

## User Scenarios & Testing *(mandatory)*

### User Story 1 - Email about what concerns me (Priority: P1)

When the club configures its SMTP server, members get email about changed or new events, announcements, shift
reminders, *Helpers wanted*, missing answers, squad calls and coach messages, each with their own switch. The
first ride request of an event goes to the drivers already offering a ride, under the coach-message switch.

**Why this priority**: members don't open the app daily.

**Independent Test**: change an event and check who is emailed once.

**Acceptance Scenarios**:

1. **Given** a new event, **When** it is created, **Then** the team and guardians who want it are emailed. Test: `apps/api/src/test/kotlin/org/openclub/api/notifications/NotificationQueueingTest.kt::newEventsReachTheTeamAndGuardiansWhoWantThem`
2. **Given** a change, cancellation or deletion, **When** it happens, **Then** it is reported once. Test: `apps/api/src/test/kotlin/org/openclub/api/notifications/NotificationQueueingTest.kt::changesCancellationsAndDeletionsAreReportedOnce`
3. **Given** a club-wide announcement, **When** it is posted, **Then** everyone who wants it gets it. Test: `apps/api/src/test/kotlin/org/openclub/api/notifications/NotificationQueueingTest.kt::clubWideAnnouncementsReachEveryoneWhoWantsThem`
4. **Given** a shift, **When** its reminder runs, within 24 hours before the shift starts and never for a cancelled event, **Then** it goes once to the volunteer or the child's guardian. Test: `apps/api/src/test/kotlin/org/openclub/api/notifications/NotificationQueueingTest.kt::shiftRemindersGoOnceToTheVolunteerOrTheChildsGuardian`
5. **Given** missing answers, **When** reminders run, **Then** they go once two days ahead or the day before the deadline (not in its last hour), and a coach's reminder at most every twelve hours, sent only by whoever manages the team and only before the event starts, while it is not cancelled and its answer deadline has not passed. Test: `apps/api/src/test/kotlin/org/openclub/api/notifications/NotificationRemindersTest.kt::automaticAnswerRemindersGoOnceTwoDaysAheadToThoseWithoutAnswer`, `apps/api/src/test/kotlin/org/openclub/api/notifications/NotificationRemindersTest.kt::withADeadlineTheAutomaticReminderGoesInTheDayBeforeIt`, `apps/api/src/test/kotlin/org/openclub/api/notifications/NotificationRemindersTest.kt::coachesRemindThoseWithoutAnswerAtMostEveryTwelveHours`, `apps/api/src/test/kotlin/org/openclub/api/notifications/NotificationRemindersTest.kt::aCoachsReminderIsRefusedOnceTheEventIsCancelledOrItsAnswerDeadlinePassed`
6. **Given** a member's switches, **When** they change them, **Then** only their own settings change. Test: `apps/api/src/test/kotlin/org/openclub/api/notifications/NotificationSettingsHttpTest.kt::membersReadAndChangeOnlyTheirOwnSettings`, `apps/web/src/notifications.test.ts::sends only the eight switches and the language with CSRF`
7. **Given** a team announcement, **When** it is posted, **Then** the team's members and the guardians of its children who want it get it. Test: `apps/api/src/test/kotlin/org/openclub/api/notifications/NotificationQueueingTest.kt::teamAnnouncementsReachTheTeamAndItsChildrensGuardians`
8. **Given** drivers offering a ride, **When** the first ride request of the event is made, **Then** each driver gets one message that names nobody. Test: `apps/api/src/test/kotlin/org/openclub/api/teams/RideHttpTest.kt::aRideRequestIsSeenLikeTheRidesAndEndsWithABookedSeat`, `apps/api/src/test/kotlin/org/openclub/api/teams/RideHttpTest.kt::aFormerGuardiansOldOfferGetsNoRideWantedMessage`, `apps/api/src/test/kotlin/org/openclub/api/teams/RideHttpTest.kt::aDriverWhoTurnedCoachMessagesOffGetsNoRideWantedMessage`

---

### User Story 2 - Push without content (Priority: P2)

Push sends only empty wake-ups; the phone then fetches the subjects of its member's recent messages from the club's server, never their text.

**Why this priority**: no message content passes through the push providers.

**Independent Test**: subscribe a device, trigger a message, read the inbox.

**Acceptance Scenarios**:

1. **Given** a device, **When** it subscribes, **Then** only https endpoints of at most 1,000 characters on port 443 of the operator's allowed push hosts are accepted, and a member keeps at most the five newest devices. Test: `apps/api/src/test/kotlin/org/openclub/api/notifications/PushHttpTest.kt::aDeviceSubscribesOnlyOnTheOperatorsPushHosts`, `apps/api/src/test/kotlin/org/openclub/api/notifications/PushConfigTest.kt::onlyHttpsEndpointsOnTheConfiguredHosts`, `apps/web/src/push.test.ts::sends the endpoint to subscribe and unsubscribe`
2. **Given** a message, **When** it is sent, **Then** it wakes the device once and the device reads only its own inbox. Test: `apps/api/src/test/kotlin/org/openclub/api/notifications/PushHttpTest.kt::aMessageWakesTheDeviceOnceAndTheDeviceReadsOnlyItsOwnInbox`
3. **Given** a subscribed device, **When** it unsubscribes or push is off, **Then** nothing is sent. Test: `apps/api/src/test/kotlin/org/openclub/api/notifications/PushHttpTest.kt::unsubscribingAndPushOff`, `apps/api/src/test/kotlin/org/openclub/api/notifications/PushHttpTest.kt::withoutPushConfigurationNothingSubscribes`
4. **Given** a push service that is unavailable (no answer, or any answer but success, 404 or 410), **When** a device cannot be woken, **Then** it is tried again after 1, 5, 15 and 60 minutes and then left until the next message; a device that fails for 10 messages in a row is removed, and repeated attempts for one message do not count. Test: `apps/api/src/test/kotlin/org/openclub/api/notifications/PushHttpTest.kt::aDeviceWhosePushServiceIsUnavailableIsTriedAgain`, `apps/api/src/test/kotlin/org/openclub/api/notifications/PushHttpTest.kt::aMessageWakesTheDeviceOnceAndTheDeviceReadsOnlyItsOwnInbox`

---

### User Story 3 - Undelivered email (Priority: P3)

Emails that cannot be delivered are shown to editors so they can check the address.

**Why this priority**: wrong addresses otherwise go unnoticed.

**Independent Test**: let an email bounce and look at the overview.

**Acceptance Scenarios**:

1. **Given** an undelivered email, **When** an editor opens the overview, **Then** it waits there until dismissed, for at most 30 days. Test: `apps/api/src/test/kotlin/org/openclub/api/notifications/EmailFailureHttpTest.kt::editorsSeeAndDismissUndeliveredEmails`, `dev/auth-e2e/club-f-administration.spec.js::an undelivered email waits on the overview until it is dismissed`

### Edge Cases

- Without an SMTP host, email is off, also when push is on (messages are then queued without text); partial or invalid settings are rejected; subjects never carry line breaks. Test: `apps/api/src/test/kotlin/org/openclub/api/notifications/PushHttpTest.kt::aMessageWakesTheDeviceOnceAndTheDeviceReadsOnlyItsOwnInbox`, `apps/api/src/test/kotlin/org/openclub/api/notifications/MailConfigTest.kt::withoutAHostEmailIsOff`, `apps/api/src/test/kotlin/org/openclub/api/notifications/MailConfigTest.kt::partialOrInvalidSettingsAreRejected`, `apps/api/src/test/kotlin/org/openclub/api/notifications/MailConfigTest.kt::subjectsNeverCarryLineBreaks`
- The outbox sends in parallel up to a limit, retries, skips and cleans up. Test: `apps/api/src/test/kotlin/org/openclub/api/notifications/NotificationDeliveryTest.kt::sendDueSendsInParallelButNeverMoreThanTheLimitAndSettlesEveryMessage`, `apps/api/src/test/kotlin/org/openclub/api/notifications/NotificationDeliveryTest.kt::theOutboxSendsRetriesSkipsAndCleansUp`
- A reminder that cannot be prepared holds up neither the other reminders nor the sending of email. Test: `apps/api/src/test/kotlin/org/openclub/api/notifications/NotificationDeliveryTest.kt::aReminderThatFailsHoldsUpNeitherTheOthersNorSending`

## Requirements *(mandatory)*

### Functional Requirements

- **FR-001**: Each kind of notification has the member's own switch; members change only their own. → US1-6, US1-1, US1-3, US1-4, US1-7, US2-3
- **FR-002**: Each change is reported once; reminders are rate-limited, and a coach's reminder is refused until twelve hours after the last one. → US1-2, US1-5, US1-8
- **FR-003**: Push payloads are empty; the device itself fetches only the subjects of its member's messages from the club's server. → US2-2, US2-1
- **FR-004**: Sent message text is kept 7 days (owner decision 2026-12-18; an invitation's text, which carries its one-time link, is cleared once sent), unsent 2 days; undelivered (subject only) 30 days for editors. → US3-1, EC-2
- **FR-005**: Email is off without an SMTP host: the settings say so, and messages queued for push then carry no text; partial or invalid mail settings are refused, and subjects never carry line breaks. → EC-1
- **FR-006**: A failure stays contained: one failing reminder never stops the others or sending, and a push service that is unavailable is tried again up to four times within about 80 minutes. → EC-3, US2-4

### Key Entities

- **Notification settings**, **Outbox message**, **Push subscription**, **Email failure**.

## Success Criteria *(mandatory)*

- **SC-001**: Every acceptance scenario above names at least one passing test (checked by `dev/check-spec-tests.py`).
