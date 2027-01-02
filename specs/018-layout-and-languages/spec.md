# Feature Specification: Layout and languages

**Feature Branch**: `018-layout-and-languages` (backwards spec; built before Spec Kit)

**Created**: 2026-12-16

**Status**: Implemented

**Input**: [features.md](../../docs/features.md), *Layout*. Describes the behaviour on `main` on 2026-12-16.

**Code**: `apps/web/src/{App,AdminPage,FamilyPage,TabIcon,LanguageChoice,BackLink,ErrorBoundary,Reveal}.tsx`, `apps/web/src/{routes,access,language,dates,network,phone,contactLinks}.ts`, `apps/web/public/*`, `apps/web/index.html`

## User Scenarios & Testing *(mandatory)*

### User Story 1 - One page per task (Priority: P1)

Pages are organised by task: *Start*, *Schedule*, *Family*, and *Team* or *Administration* only for people who can use
them.

**Why this priority**: members find their top task in one or two taps.

**Independent Test**: sign in as a plain member and as a coach and compare the menu.

**Acceptance Scenarios**:

1. **Given** a plain member, **When** the menu is built, **Then** it shows nothing extra (reading the venue list, which every member may, does not open *Administration*; only its `canManage` does); each permission maps to its entry. Test: `apps/web/src/access.test.ts::shows nothing extra to a plain member`, `apps/web/src/access.test.ts::maps each read-only probe to its entry`, `apps/web/src/access.test.ts::gives each permission exactly its own entry`, `apps/web/src/access.test.ts::opens Administration for every admin right but not for team rights alone`
2. **Given** a failure other than denial, **When** the menu is built, **Then** the entry stays so its page can offer a retry. Test: `apps/web/src/access.test.ts::hides only on denial: other failures keep the entry so its page can offer a retry`
3. **Given** an address, **When** it is opened, **Then** each page stays under its tab, and unknown or malformed addresses open *Start*. Test: `apps/web/src/routes.test.ts::opens Start for empty, unknown, invitation and malformed fragments`, `apps/web/src/routes.test.ts::keeps every part of Family under the family tab`, `apps/web/src/routes.test.ts::keeps an event under the schedule tab`, `apps/web/src/routes.test.ts::keeps every team page under the team tab`, `apps/web/src/routes.test.ts::keeps a coach event under the team tab`, `apps/web/src/routes.test.ts::keeps the venues under the schedule tab and every admin page under the admin tab`

---

### User Story 2 - Phone first, in four languages (Priority: P1)

Every page works on a 390 px phone in German, in all four languages and with the keyboard; it can be added to the home
screen; dates follow Swiss formats. Push notifications, which the service worker shows, use the phone's language: the
service worker cannot read the choice made in the app.

**Why this priority**: most members use a phone, in German, French or Italian.

**Independent Test**: open every page in German at 390 px.

**Acceptance Scenarios**:

1. **Given** a 390 px phone in German, **When** every page is opened, **Then** none scrolls sideways and no button cuts its text. Test: `dev/auth-e2e/club-h-languages-validation.spec.js::in German on a 390 px phone, no page scrolls sideways, no button cuts its text and every control is named`
2. **Given** each language, **When** member, team and permission pages are used, **Then** they work, with the keyboard too. Test: `dev/auth-e2e/club-h-languages-validation.spec.js::member, team and permission pages work in every language, with the keyboard`, `apps/web/src/language.test.ts::accepts the four supported primary language tags`
3. **Given** any page, **When** it is checked, **Then** it has one main region and heading, named controls and valid references, and the home-screen manifest is served by the app. Test: `dev/auth-e2e/club-h-languages-validation.spec.js::pages have one main region and heading, named controls and valid references`, `dev/auth-e2e/club-h-languages-validation.spec.js::in German on a 390 px phone, no page scrolls sideways, no button cuts its text and every control is named`
4. **Given** dates and times, **When** shown, **Then** they follow the Swiss formats in every language. Test: `apps/web/src/dates.test.ts::formats calendar dates and instants the Swiss way in every language`
5. **Given** a device, **When** the app opens, **Then** it uses the language chosen on this device, else the browser's language if it is one of the four, else German. Test: `apps/web/src/language.test.ts::prefers saved selection and falls back safely`, `apps/web/src/language.test.ts::reads the choice the app saves on this device`

---

### User Story 3 - Sessions and updates (Priority: P2)

An ended session sends the app back to sign-in once; a new deployment is noticed; requests time out.

**Why this priority**: members keep the app open for days.

**Independent Test**: expire the session and make a request.

**Acceptance Scenarios**:

1. **Given** an ended session, **When** an API call finds it, **Then** the app is told once; a 401 from the sign-in check (`/api/v1/session`), the public reads (`/api/v1/public/…`), `/api/v1/join-requests` and `/api/v1/calendar/…` never counts, and after a successful answer (not after a refusal or a server error) a later 401 tells the app again. Test: `apps/web/src/network.test.ts::tells the app once when an API call finds the session ended`, `apps/web/src/network.test.ts::tells the app again after a successful answer`, `apps/web/src/network.test.ts::tells the app again only after a successful answer, not after a refusal or a server error`
2. **Given** a newer deployed build, **When** the tab returns, **Then** it is seen, asking at most once a minute. Test: `apps/web/src/network.test.ts::sees a newer deployed build`, `apps/web/src/network.test.ts::checks for a newer build when the tab returns, at most once a minute, and tells once`
3. **Given** a slow request, **When** the timeout passes (30 seconds), **Then** it gives up, also when the caller passed its own signal, and honours the caller's own cancel, also one made before the request started; the timeout covers reaching the server and the response headers, not reading the body. Test: `apps/web/src/network.test.ts::gives up after the timeout and honours the caller’s own cancel`, `apps/web/src/network.test.ts::gives up at once when the caller cancelled before the request started`, `apps/web/src/network.test.ts::gives up after 30 seconds by default`

## Requirements *(mandatory)*

### Functional Requirements

- **FR-001**: Menu entries show only to people who can use them; admin areas are never revealed to members. → US1-1, US1-2
- **FR-002**: Every page fits 390 px in German, works with the keyboard and in DE, FR, IT and EN. → US2-1, US2-2, US2-4, US2-5
- **FR-003**: Fonts and the manifest are served by the app itself. → US2-3
- **FR-004**: Every page stays under its tab; unknown or malformed addresses open *Start*. → US1-3
- **FR-005**: The app is told once when its session ended or a newer build is deployed, and a slow request gives up without breaking the caller's own cancel. → US3-1, US3-2, US3-3

### Key Entities

- **Route** (tab, page), **Language** (de, fr, it, en).

## Success Criteria *(mandatory)*

- **SC-001**: Every acceptance scenario above names at least one passing test (checked by `dev/check-spec-tests.py`).
