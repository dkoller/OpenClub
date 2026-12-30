# Feature Specification: Helper duty

**Feature Branch**: `009-helper-duty` (backwards spec; built before Spec Kit)

**Created**: 2026-12-16

**Status**: Implemented

**Input**: [features.md](../../docs/features.md), *Helper duty*. Describes the behaviour on `main` on 2026-12-16.

**Code**: `apps/api/src/main/kotlin/org/openclub/api/fees/HelperDuty*.kt`, `apps/web/src/HelperDuty.tsx`, `apps/web/src/helperDuty.ts`

## User Scenarios & Testing *(mandatory)*

### User Story 1 - Shifts owed per season (Priority: P2)

The treasurer sets a number of helper shifts per season and sees who still owes some; each family sees its own count.

**Why this priority**: clubs depend on volunteers; the quota makes it fair.

**Independent Test**: set a quota, sign up for shifts, read the counts.

**Acceptance Scenarios**:

1. **Given** a treasurer, **When** they set the quota and the season's start month, **Then** only treasurers can; the quota is 0 to 50 (0, the default, means no helper duty) and the month 1 to 12 (default August). The season starts on the first day of that month in club time and lasts a year. Test: `apps/api/src/test/kotlin/org/openclub/api/fees/HelperDutyHttpTest.kt::onlyTreasurersSetTheQuota`, `apps/web/src/helperDuty.test.ts::saves the quota and month`
2. **Given** shifts this season, **When** the treasurer reads the overview, **Then** it lists the liable people (active adults who are in a team or are the guardian of an active minor in a team) and counts started shifts of this season whose event was not cancelled, for parents too (a guardian only for a child who is still a minor today). Test: `apps/api/src/test/kotlin/org/openclub/api/fees/HelperDutyHttpTest.kt::theOverviewCountsStartedShiftsOfThisSeasonForParentsToo`, `apps/api/src/test/kotlin/org/openclub/api/fees/HelperDutyHttpTest.kt::aChildWhoCameOfAgeNoLongerCountsForTheGuardian`
3. **Given** a member or family, **When** they look, **Then** each sees their own count; someone who is not liable sees a quota of 0, and a signed-in account without an active member record is refused (403). Test: `apps/api/src/test/kotlin/org/openclub/api/fees/HelperDutyHttpTest.kt::eachPersonSeesTheirOwnCount`, `apps/web/src/helperDuty.test.ts::reads the own count and the overview strictly`

## Requirements *(mandatory)*

### Functional Requirements

- **FR-001**: Only treasurers set the quota and read the overview; each person sees only their own count. → US1-1, US1-3
- **FR-002**: A shift counts once it has started, its event was not cancelled and it falls in the current season; only liable people owe shifts. → US1-2

### Key Entities

- **Helper quota** (shifts per season, start month), **Shift sign-up**.

## Success Criteria *(mandatory)*

- **SC-001**: Every acceptance scenario above names at least one passing test (checked by `dev/check-spec-tests.py`).
