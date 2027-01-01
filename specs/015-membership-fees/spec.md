# Feature Specification: Membership fees

**Feature Branch**: `015-membership-fees` (backwards spec; built before Spec Kit)

**Created**: 2026-12-16

**Status**: Implemented

**Input**: [features.md](../../docs/features.md), *Membership fees*. Describes the behaviour on `main` on 2026-12-16.

**Code**: `apps/api/src/main/kotlin/org/openclub/api/fees/{FeeHttpRoutes,FeeRouteInputs,MembershipFees,QrBillHttpRoutes,QrBills}.kt`, `apps/web/src/{FeeAdmin,MyFees,PaymentDetailsForm}.tsx`, `apps/web/src/{fees,bankFile}.ts`

## User Scenarios & Testing *(mandatory)*

### User Story 1 - Fee periods (Priority: P1)

A treasurer with `MANAGE_FEES` creates fee periods for all active members, optionally with other amounts for children
and adult players (0 meaning no fee), adjusts or excludes single members; every change is logged. A member included
by hand pays the period's base amount, which the treasurer can then change. A period's name and due date can be
changed; deleting a period and all its fees needs its exact name typed as confirmation. A period's name has 1–200
characters without control characters and differs from every other period's name, ignoring case; due and paid dates
fall in 2000–2099; amounts are whole cents from 0 to CHF 100,000.

**Why this priority**: fees are the club's income.

**Independent Test**: create a period with child and player amounts and adjust one member.

**Acceptance Scenarios**:

1. **Given** a treasurer, **When** they manage periods and fees, **Then** it works within the limits above and every change is logged. Test: `apps/api/src/test/kotlin/org/openclub/api/fees/FeeHttpTest.kt::theTreasurerManagesPeriodsAndFeesAndEveryChangeIsAudited`, `apps/api/src/test/kotlin/org/openclub/api/fees/FeeHttpTest.kt::periodLimitsHoldOnBothSidesAndNamesStayUniqueWhenRenamed`, `apps/web/src/fees.test.ts::writes with CSRF and maps statuses`
2. **Given** a period with group amounts, **When** it is created, **Then** children and players get their own amount and 0 means no fee. Test: `apps/api/src/test/kotlin/org/openclub/api/fees/FeeGroupsAndPaymentsHttpTest.kt::aPeriodChargesChildrenAndPlayersTheirOwnAmountAndZeroMeansNoFee`
3. **Given** the browser, **When** a treasurer creates a period and marks a fee paid, **Then** it shows paid. Test: `dev/auth-e2e/club-f-administration.spec.js::a fee period, a paid fee, payment details and a QR bill`

---

### User Story 2 - Payments from the bank file (Priority: P2)

Payments are marked by hand or from the bank's camt.054/053 file, which is read in the browser and never uploaded.

**Why this priority**: saves matching payments by hand.

**Independent Test**: load a camt.054 file and mark the matching fees.

**Acceptance Scenarios**:

1. **Given** a camt.054 or camt.053 file, **When** it is opened in the browser, **Then** the booked credits are read and other files are refused. Test: `apps/web/src/bankFile.test.ts::reads the booked credits of a camt.054, with references, amounts and dates`, `apps/web/src/bankFile.test.ts::reads a camt.053 with prefixed names and an entry without details`, `apps/web/src/bankFile.test.ts::refuses other files and anything that is not well-formed`
2. **Given** the read credits, **When** they are matched, **Then** only open fees with the same reference and amount in CHF are sent, everything else is listed. Test: `apps/web/src/bankFile.test.ts::sends only open fees with the same reference and amount, and lists everything else`
3. **Given** references, **When** the server marks fees paid, **Then** each open fee is marked once, by either reference form (QR reference or creditor reference, spaces and case ignored), so bills printed before the club changed its account still count; the amount is compared in the browser (US2-2). Test: `apps/api/src/test/kotlin/org/openclub/api/fees/FeeGroupsAndPaymentsHttpTest.kt::aBankFilesReferencesMarkOpenFeesPaidOnce`, `apps/web/src/fees.test.ts::marks fees paid by reference and reads the counts strictly (1.46.0)`

---

### User Story 3 - My fees and the QR bill (Priority: P1)

Members see *My fees*, guardians their children's; once the treasurer has entered the club's account, they download a
Swiss QR bill (A4 PDF) for each open fee.

**Why this priority**: members pay with their banking app.

**Independent Test**: enter payment details, download a QR bill as a guardian.

**Acceptance Scenarios**:

1. **Given** fees, **When** members look, **Then** they see their own and their children's fees, and the export has them. Test: `apps/api/src/test/kotlin/org/openclub/api/fees/FeeHttpTest.kt::membersSeeTheirOwnAndTheirChildrensFeesAndTheExportHasThem`, `apps/web/src/fees.test.ts::reads periods, fees and own fees strictly`
2. **Given** a treasurer, **When** they enter the payment details, **Then** only treasurers read and replace them. Test: `apps/api/src/test/kotlin/org/openclub/api/fees/QrBillHttpTest.kt::treasurersReadAndReplaceThePaymentDetails`
3. **Given** an open fee, **When** a member or guardian downloads the bill, **Then** they get an A4 PDF QR bill. Test: `apps/api/src/test/kotlin/org/openclub/api/fees/QrBillHttpTest.kt::membersAndGuardiansDownloadTheBillOfAnOpenFee`, `apps/api/src/test/kotlin/org/openclub/api/fees/SwissPaymentsTest.kt::theBillIsAnA4Pdf`
4. **Given** account and references, **When** they are checked, **Then** IBAN, QR-IBAN, QR and creditor references, field limits and the message follow the Swiss rules. Test: `apps/api/src/test/kotlin/org/openclub/api/fees/SwissPaymentsTest.kt::ibansOfSwitzerlandAndLiechtensteinWithAValidChecksumAreAccepted`, `apps/api/src/test/kotlin/org/openclub/api/fees/SwissPaymentsTest.kt::aQrIbanIsRecognisedByItsInstitutionId`, `apps/api/src/test/kotlin/org/openclub/api/fees/SwissPaymentsTest.kt::qrReferencesHave27DigitsAndAValidCheckDigit`, `apps/api/src/test/kotlin/org/openclub/api/fees/SwissPaymentsTest.kt::creditorReferencesFollowIso11649`, `apps/api/src/test/kotlin/org/openclub/api/fees/SwissPaymentsTest.kt::paymentDetailsFollowTheQrBillFieldLimits`, `apps/api/src/test/kotlin/org/openclub/api/fees/SwissPaymentsTest.kt::theMessageNamesThePeriodAndTheMemberWithin140Characters`

## Requirements *(mandatory)*

### Functional Requirements

- **FR-001**: Only treasurers (`MANAGE_FEES`) manage periods, fees and payment details; every change is logged, to a fee or to a period (created, renamed or moved, deleted). → US1-1, US3-2, US1-3
- **FR-002**: The bank file is read in the browser only and never uploaded; OpenClub tracks payments and processes none. → US2-1, US2-2, US2-3
- **FR-003**: Members see their own and their children's fees and download a QR bill for each open fee. → US3-1, US3-3
- **FR-004**: A period has amounts per group (children, players, others); 0 means no fee. → US1-2
- **FR-005**: Bills follow the Swiss payment standard: IBAN or QR-IBAN, QR or creditor reference, field limits and message. → US3-4

### Key Entities

- **Fee period**, **Fee** (member, amount, status, reference), **Payment details** (IBAN or QR-IBAN, holder, address).

## Success Criteria *(mandatory)*

- **SC-001**: Every acceptance scenario above names at least one passing test (checked by `dev/check-spec-tests.py`).
