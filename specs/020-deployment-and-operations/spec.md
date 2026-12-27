# Feature Specification: Deployment and operations

**Feature Branch**: `020-deployment-and-operations` (backwards spec; built before Spec Kit)

**Created**: 2026-12-16

**Status**: Implemented

**Input**: [features.md](../../docs/features.md), *Deployment*; [infomaniak-demo.md](../../docs/deployment/infomaniak-demo.md). Describes the behaviour on `main` on 2026-12-16.

**Code**: `dev/deployment/*`, `compose*.yaml`, `apps/*/Dockerfile`, `apps/api/src/main/kotlin/org/openclub/api/club/{BootstrapCli,FirstClubBootstrap,AdminRecovery,AdminRecoveryCli}.kt`, `apps/api/src/main/kotlin/org/openclub/api/database/{DatabaseRuntime,AuditTrailCli,OperatorInput}.kt`, `apps/api/src/main/kotlin/org/openclub/api/Main.kt`, `.github/workflows/deploy-acpt.yml`, `apps/api/src/main/resources/db/migration/*`

## User Scenarios & Testing *(mandatory)*

### User Story 1 - One command on a VPS (Priority: P1)

The operator deploys the whole stack on an Infomaniak VPS with one command driven by one settings file; a green merge
deploys automatically and the run proves the live build.

**Why this priority**: a volunteer must be able to run it.

**Independent Test**: run the deploy and check the live versions.

**Acceptance Scenarios**:

1. **Given** the one-host kit, **When** CI validates it, **Then** the demo kit and the sign-in service's discovery work. Test: `.github/workflows/compose-smoke.yml::Validate one-host demo kit (Infomaniak runbook) and production Rauthy discovery`
2. **Given** a green merge, **When** it deploys, **Then** the web app and the API report exactly the deployed commit. Test: `.github/workflows/deploy-acpt.yml::Check that the live app is this build`, `apps/api/src/test/kotlin/org/openclub/api/HealthTest.kt::versionReportsTheBuildId`
3. **Given** the live demo, **When** a deploy finishes, **Then** a member can sign in and read their events. Test: `.github/workflows/deploy-acpt.yml::Sign in to the live demo`
4. **Given** the stack, **When** it starts, **Then** readiness needs the database and liveness does not. Test: `apps/api/src/test/kotlin/org/openclub/api/HealthTest.kt::readinessRequiresDatabaseButLivenessDoesNot`, `.github/workflows/compose-smoke.yml::Verify failed database readiness does not masquerade as liveness`

---

### User Story 2 - Backup and restore (Priority: P1)

An encrypted backup holds the database, the sign-in service's data and the secrets, and restores onto a new server.

**Why this priority**: required for real data (M2).

**Independent Test**: back up, check, restore onto a fresh stack.

**Acceptance Scenarios**:

1. **Given** a backup, **When** CI runs the drill, **Then** an isolated backup restores; the demo kit's own backup is encrypted, owner-only and refused with a wrong key, and a fresh restore refuses a server that already has a demo, and restores onto a new one. Test: `.github/workflows/synthetic-restore.yml::Run isolated synthetic backup and restore`, `.github/workflows/compose-smoke.yml::Validate one-host demo kit (Infomaniak runbook) and production Rauthy discovery`
2. **Given** data, **When** services restart, **Then** it persists. Test: `.github/workflows/compose-smoke.yml::Prove synthetic Flyway club persistence across service restart`

---

### User Story 3 - Upgrades and operator commands (Priority: P2)

Upgrades migrate any older schema with its data; the operator bootstraps the first club, recovers the sole administrator
and reads the audit trail from the command line.

**Why this priority**: keeps an installation alive across versions.

**Independent Test**: upgrade a version-1 database; bootstrap a club.

**Acceptance Scenarios**:

1. **Given** an older installation, **When** it upgrades, **Then** schema and data reach the current version intact, and a changed applied migration is refused. Test: `apps/api/src/test/kotlin/org/openclub/api/database/MigrationUpgradeTest.kt::anInstallationAtSchemaVersion5WithDataUpgradesToTheCurrentSchemaIntact`, `apps/api/src/test/kotlin/org/openclub/api/database/MigrationUpgradeTest.kt::aMigrationWhoseChecksumChangedAfterItWasAppliedIsRefused`
2. **Given** a fresh installation, **When** the operator bootstraps, **Then** a verified account becomes the only first administrator, atomically, with an exact confirmation phrase; the club name and the administrator's names take 1–200 characters, the slug 3–60 lower-case letters, digits and single hyphens, the email 3–320 and the phone 1–40 characters, and the birth date lies after 1 January 1850 and before today. Test: `apps/api/src/test/kotlin/org/openclub/api/club/FirstClubBootstrapTest.kt::verifiedAccountBecomesOnlyFirstAdminAtomically`, `apps/api/src/test/kotlin/org/openclub/api/club/FirstClubBootstrapTest.kt::invalidAdministratorDataCannotInitializeClub`, `apps/api/src/test/kotlin/org/openclub/api/club/OperatorCliInputTest.kt::bootstrapRequiresTheExactConfirmationPhrase`, `dev/auth-e2e/club-setup.spec.js::verified login gains club access only after restricted operator bootstrap`
3. **Given** a lost sole administrator, **When** the operator recovers, **Then** only that administrator is rebound to a verified unlinked account and old sessions end. Test: `apps/api/src/test/kotlin/org/openclub/api/club/AdminRecoveryTest.kt::rebindsOnlySoleAdminToVerifiedUnlinkedAccountAndRevokesOldSessions`, `apps/api/src/test/kotlin/org/openclub/api/club/AdminRecoveryTest.kt::competingRecoveriesCannotBothReplaceTheSameAdministrator`
4. **Given** the audit trail, **When** the operator reads it, **Then** it is newest first, filterable (the member filter matches the event's target member), at most 5,000 rows (200 by default), identifiers only, and reading changes nothing. Test: `apps/api/src/test/kotlin/org/openclub/api/database/AuditTrailTest.kt::filterDefaultsAndValidationHappenBeforeAnyDatabaseConnection`, `apps/api/src/test/kotlin/org/openclub/api/database/AuditTrailTest.kt::theTrailIsReadNewestFirstAndCanBeFiltered`, `apps/api/src/test/kotlin/org/openclub/api/database/AuditTrailTest.kt::readingChangesNothing`, `apps/api/src/test/kotlin/org/openclub/api/database/AuditTrailTest.kt::outputIsTabSeparatedIdentifiersOnlyWithEmptyCellsShownAsDashes`

## Requirements *(mandatory)*

### Functional Requirements

- **FR-001**: One settings file and one command deploy the stack; a green merge deploys automatically and the run fails unless both web and API report the deployed commit. → US1-2, US1-1, US1-3
- **FR-002**: Backups are encrypted to a key kept off the server and restore onto a new server. → US2-1, US2-2
- **FR-003**: Operator commands check the confirmation phrase and that every required value is present and well-formed before connecting,; the field rules (lengths, slug, birth date) are checked after connecting, before the club is created. They need explicit confirmation. → US3-2, US3-3
- **FR-004**: Readiness needs the database; liveness does not. → US1-4
- **FR-005**: An upgrade brings schema and data to the current version intact; a changed, already applied migration is refused. → US3-1
- **FR-006**: The operator reads the audit trail newest first, filtered, identifiers only, and reading changes nothing. → US3-4

### Key Entities

- **Settings file**, **Backup** (encrypted archive), **Schema version**.

## Success Criteria *(mandatory)*

- **SC-001**: Every acceptance scenario above names at least one passing test (checked by `dev/check-spec-tests.py`).
