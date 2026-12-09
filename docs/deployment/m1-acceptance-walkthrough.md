# M1 acceptance walkthrough on the hosted demo (operator checklist)

**For the operator (the owner, [ADR-0008](../decisions/0008-owner-decisions-2026-11-18.md) decision 30) after the
[Infomaniak runbook](infomaniak-demo.md).** Work through it in one sitting (about 75 to 110 minutes) and copy the results
table at the end into [#28](https://github.com/dkoller/OpenClub/issues/28). Everything is synthetic: use only the
fictional demo data and `example.invalid` addresses. Never paste secrets, cookies, account IDs, tokens or screenshots
containing them into the issue.

Hostnames below are the examples from `/etc/openclub/demo.yaml` (`clubHost`, `idHost`); use yours. The generated
secrets are in its `envDirectory`. Use a
desktop browser in a private window per person; you need **three** Rauthy users, created in the Rauthy admin UI
(`https://id.example.ch/auth/v1/admin`): `admin@…` (you, the club administrator), `coach@…` and `parent@…`.

## A. Deploy and first club (runbook sections 3 to 7)

- [ ] A1 `deploy-demo.sh` finished with the HTTPS probe passing. Note the date.
- [ ] A2 Optional email configured; a Rauthy password-reset email for `coach@…` arrives. For H7 also set
      `email.app: true` ([demo runbook, step 5](infomaniak-demo.md#5-email-for-rauthy-and-the-app-infomaniak-mailbox)).
- [ ] A3 Signed in as `admin@…`, bootstrapped the club, ran the demo seed. The club page shows the administration.

## B. Languages and members (as the administrator)

- [ ] B0 On a phone (or a narrow window): the menu sits at the bottom with *Start*, *Schedule*, *Family*, *Team* and
      *Administration*; *Administration* opens on *Waiting for you*, which lists the seeded join request (Mila Baumann,
      applied for by Patrick Baumann). A reload keeps the open page. *Fees* → a period shows one card per member, nothing scrolls sideways.
- [ ] B1 Switch DE, EN, FR, IT: headings, buttons and messages change; nothing stays in another language.
- [ ] B2 *Manage members*: search "Keller" finds Noah Keller; *Details* shows his birth date and no contacts.
- [ ] B3 *Add member*: an adult without email or phone is refused; with both it is created.
- [ ] B4 *Edit* that adult: the form is prefilled; change the phone; *Details* shows the new phone.
- [ ] B5 *Archive* the adult, then *Undo archive*: back in the list. Archive again; the *Archive* page (link above the member list) lists them with the
      date; *Reactivate* brings them back.
- [ ] B6 The anonymous member list (signed out, or `https://club.example.ch/api/v1/public/members`) shows minors only as
      first name plus initial (for example "Lea B.").
- [ ] B7 *Family* shows one link per part (*My profile*, *Absences*, *Fees*, *Calendar subscription*, *Email
      notifications*; no *My children* for the administrator); each opens its own page with *← Family*. *My profile* shows the administrator's own record and role; change the phone, *Save contacts*, reload: the new
      phone is kept and nothing else changed.
- [ ] B8 *Administration* → *Fees*: create "Saison 2026/27" (due date, CHF 150); its card says how many fees are open
      and how much is outstanding. *Open* it: every active member is listed; *Mark paid* for one, *Change amount* for
      another, *Exclude* a third; the card's totals change. After a reload *Family* shows how many fees are open and *Family* → *Fees* shows the
      administrator's own fee. Only members with the `MANAGE_FEES` permission see the panel.
- [ ] B9 *Excel import and export* (link above the member list): download the member list and open it in Excel (umlauts and phone numbers shown
      correctly). Add two new rows and one copy of an existing member, *Save As* → *CSV UTF-8*, *Check file*: 2 will be
      imported, 1 already exists; *Import 2 members*: both appear in *Manage members*.
- [ ] B10 *Announcements* on *Start*: *New announcement*, post one to the whole club with two lines of text; it shows with *Whole club* and both lines.
      As `coach@…` in C3 post one for Junioren U14 only; `parent@…` in D3 sees both, a member of another team only the
      club-wide one.
- [ ] B11 *Family* → *My profile*: untick *Show my name on the public member list*; the anonymous list (B6) no longer shows the
      administrator; tick it again. *Family* → *Email notifications* says the club sends no emails (the demo has no SMTP server).
- [ ] B12 *Family* → *Calendar subscription*: *Create link*, add it to a phone or desktop calendar ("subscribe" /
      "from URL"); the U14 dates from C4 appear after the next refresh. *Revoke link*: the calendar stops updating.
- [ ] B13 *Administration* → *Settings* → *Colours, style and logo* (OpenAPI 1.48–1.50): pick a *Club colour* on which white text is
      hard to read (e.g. yellow): refused. Pick a dark one and an *Accent colour*, *Save look*: after a reload the buttons
      have the club colour, the header has a stripe in the accent colour and the current tab is marked in it, on a phone and a
      laptop and in all four languages. *Same as club colour* then *Save look*: the stripe takes the club colour.
      Set *Headings* to *Slab serif (Zilla Slab)* and *Buttons* to *Fully rounded*, *Save look*: the headings of every page
      (and the club name at the top) are in the slab serif and all buttons are pills, also after a reload and signed out;
      the text stays Atkinson Hyperlegible and nothing is cut off on a phone.
      *Upload logo* (PNG or JPEG, at most 200 KB; an SVG is refused): the logo shows in the header, also signed out.
      *Default look* and *Remove logo* go back to the standard look.

## C. Teams and permissions

- [ ] C1 *Team* → *Teams*: each team is one row with its number of members. Open Junioren U14: its page shows the
      name, *Schedule*, *Members* (with the member count), *Statistics* and *Manage team* (*Rename*, *Delete team* below it). *Members* lists its members; assign
      and remove a member. *Rename* a test team and back; on a phone (390 px) nothing scrolls sideways.
- [ ] C2 *Members* → *Invitations and accounts*: create an invitation for Peter Zürcher (adult); open the link in a second private window, sign in
      as `coach@…` and accept. The coach sees *Start*, *Schedule* and *Family*, but no *Team* or *Administration* in the menu.
- [ ] C3 As administrator, give Peter a **team** grant `MANAGE_TEAMS` for Junioren U14 only. As `coach@…` (reload): *Team* appears in the
      menu and only Junioren U14 is listed under *Teams*; on its *Members* page *Contact details* of a U14 member works; another
      team's page (pasted address `#/team/<id>`) says the team does not exist or is not visible, and its members are not reachable.
      As administrator, *Administration* → *Permissions* lists Peter under *Who can do what* with "Run teams: Junioren U14".
      On Junioren U14's page, *Rename* under *Manage team* is refused (it needs a club-wide grant): the buttons give way
      to *No permission to change this team.*
- [ ] C4 Still as `coach@…`: Junioren U14 → *Schedule*, *New event*, a training with *Repeat weekly until* three weeks later, *Add event*:
      four dates appear. Open one; under *Change, cancel or delete the event* at the bottom, *Cancel event* (marked
      *Cancelled*); on another, *Delete* and *Confirm delete*. *Start*
      (reload) lists the remaining U14 dates under *Things for you to do*, because Peter is in that team; answer *Yes*
      for one with one tap: it leaves the list. On *Team*,
      *Next events* shows the training with its open answers; opening it lists Peter Zürcher under *Yes* and the minors
      as first name plus initial under *No answer yet*.
      Tap one date in the team's *Schedule*: its page shows the same answers, then the helper shifts and rides; add
      "Bar" with 1 person; *Sign up: Me* fills it; the button for anyone else is disabled (full). Before that, the
      coach's *Team* page listed it under *Helpers missing*. The team's *Statistics* page shows *Events held: 0* and one row per member
      (dates lie ahead).
      The seeded U14 dates are there too: the first training shows Yes, No and open answers from other members; on the
      second one Luca F. counts as *No* because of an absence; the home match five days ahead has a full *Kiosk* shift
      and a *Kuchenstand* with 2 of 3 places free (also under *Helpers missing*), and two rides (one full, one with
      2 seats free).
- [ ] C5 Revoke the grant: the coach loses the team at the next reload. *Unlink account* for Peter: the coach's session ends.

## D. Guardians

- [ ] D1 Invite Sandra Gerber (adult) and accept as `parent@…`.
- [ ] D2 As administrator, *Members* → *Guardians*: find Lea Brunner (Junioren U14), add Sandra (the attestation text is shown); do the
      same for Nico Brunner (Junioren U18). A third guardian is refused after a second one.
- [ ] D3 As `parent@…` (reload): *Family* → *My children* lists Lea and Nico; *Open* shows birth date, player flag and team; change Lea's email;
      it is saved. *Start* asks *Is Lea coming?* for the seeded U14 training and the trainings from C4, and *Is Nico
      coming?* for the U18 away match; answer *No* for Lea on one, open the
      event and see the totals change, but no other member's answer. *Start* also shows *Ride for Lea* for the U14
      home match (Lea said Yes; Daniel Roth's ride, 2 seats free; Martina Wyss's full ride is not offered). *Schedule*
      has *Lea* and *Nico* buttons; *Lea* shows only her events. Nothing else about other members is visible. The
      event's page offers *Sign up: Lea* for the shift.
- [ ] D4 Remove Sandra as guardian of both: *My children* disappears for `parent@…` after a reload.

## G. Match day, planning and helper duty (OpenAPI 1.27–1.33)

Continue as `coach@…` with the `MANAGE_TEAMS` grant for Junioren U14 from C3 (give it again if C5 revoked it), and as
the administrator.

- [ ] G1 Administrator: *Administration* → *Fields and halls*, add "Halle A Musterfeld". As the coach, set it on one U14
      training; a second U14 event at an overlapping time on the same pitch is refused and names the first one.
      *Schedule* → *Fields and halls* shows the booking to every member.
- [ ] G2 Coach: on the U14 home match, tap *Squad*: tick three players, set a meeting time (a time on the match day)
      and point, *Save squad*; the title shows "3 called up". As
      `parent@…` (guardian of Lea, D2) *Schedule* shows whether Lea is called up, never the whole list.
- [ ] G3 Coach: on the U14 page, *Change several events*: cancel the U14 trainings of one week with *Check* first
      (the count is shown), then apply; *Reinstate* them the same way.
- [ ] G4 Coach: on a U14 event, *Message to the team* → *Send* answers "This club does not send emails." (the demo
      has no SMTP server).
      With SMTP configured: send to *No answer yet*; only those members (guardians for minors) get it.
- [ ] G5 Administrator: give Lea Brunner a J+S person number (*Details*). Coach: on a training that has started, *Who
      came?*: tick Lea and save. The team's *J+S attendance* check names people without a number; *Download* gives a
      semicolon-separated file with her number. Import it into a test J+S course if you have one and note the result.
- [ ] G6 Administrator: *Fees* → *Helper duty*: 2 shifts per season. `parent@…` sees the family's count under
      *Family*; the overview lists who still owes shifts.
- [ ] G7 Optional, with push configured (operator guide): as `parent@…` on a phone, *Family* → *Email notifications*
      → turn on push; a new announcement wakes the phone and the notification shows its subject. *Sign out* turns push
      off for that phone.

## E. Denial and sessions

- [ ] E1 A Rauthy user who is not a club member sees "not yet a club member" and nothing else.
- [ ] E2 *Sign out* ends the session; the back button shows no member data.
- [ ] E3 The audit trail has the expected identifier-only events (run on the server, do **not** paste the output):
      `bash dev/deployment/demo-compose.sh exec -T api java -cp '/app/lib/*' org.openclub.api.database.AuditTrailCliKt`

## F. Restart, reboot and resources

- [ ] F1 `bash dev/deployment/demo-compose.sh restart api web` then sign in again: data unchanged.
- [ ] F2 `reboot` the VPS. After a few minutes the site and sign-in work and the data is unchanged (services are
      `unless-stopped`).
- [ ] F3 Resources during a walkthrough step: `COMPOSE_PROJECT_NAME=openclub-demo bash dev/measure-synthetic-compose.sh --synthetic-only`
      and `free -m`, `df -h /`. Note the peak used memory and swap.
- [ ] F4 The Infomaniak invoice for the month (CHF, with or without VAT, plus the domain).
- [ ] F5 Optional, toward M2 ([#27](https://github.com/dkoller/OpenClub/issues/27), [#180](https://github.com/dkoller/OpenClub/issues/180)):
      [back up](infomaniak-demo.md#backups-optional), copy the file to your computer and check it with
      `restore-demo.sh --check`; note the time it took and the size. A full restore onto a second, temporary VPS
      (`deploy-demo.sh --restore`, same hostnames with DNS moved there) is the witnessed restore #27 asks for.

## H. Sign-in, invitations, season and fees (OpenAPI 1.43–1.46)

Added 2026-12-03 for the reviews of 2026-11-29 and 2026-12-02. Uses the seeded data, `parent@…` with D2 done and
`coach@…` with the C3 grant.

- [ ] H1 With Rauthy email (A2): on the sign-in page choose *Register* with a fresh address; the email arrives; after
      setting the password and signing in, the page says *This account is not yet a club member* and offers
      *Accept an invitation* (and *Join the club* while the form is on).
- [ ] H2 *Family* → *My profile* → *Where you are signed in* lists this device first with a rough name. Sign in on a
      second device, then *Sign out everywhere else*: the second device is signed out at its next action.
- [ ] H3 As `parent@…`: *Schedule* offers *Yes to all* for Lea's open U14 trainings; it answers those without an
      answer and keeps an existing *No*.
- [ ] H4 As `coach@…`: Junioren U14 → *Members*, open Lea Brunner: the guardians are listed with email and phone.
- [ ] H5 Administrator: create a team "Junioren U16 Test"; on its *Members* page *Take over from another team* →
      Junioren U14, untick one, *Add (they stay in the other team too)*, *Take over*: the message counts them and they
      are in both teams. Delete the test team afterwards.
- [ ] H6 Administrator, *Fees*: *New fee period* "Test groups" with CHF 150, *Children under the adult age* 80 and
      *Adult players* 0: the card shows the three amounts, Lea's fee is CHF 80.00 and adult players are under
      *Excluded*. Delete the period afterwards. Reading a bank file is covered by the CI browser test; do not try it
      with a real bank file on the demo.
- [ ] H7 Only with the app's email on (A2, `email.app: true`): add a test member whose email address you read (for
      example a `+h7` alias of your own mailbox), then *Invitations and accounts* → that member, *Send by email*
      ticked: the email arrives with the link. *Invite everyone without a sign-in* reports how many it sent; the seeded
      `@example.invalid` members are among them, so expect bounces in the sending mailbox.
- [ ] H8 Last: invite a new test member (copy the link), accept it with the H1 account, then archive that member as
      administrator (*Archive*, the confirmation says the sign-in ends). The H1 browser is signed out at its next
      action; *Members* → *Archive* lists the member.

## Results for #28 (copy, fill, no secrets)

| Evidence | Result |
| --- | --- |
| Operator and host | Owner; Infomaniak VPS Lite \_ vCPU / \_ GB; Ubuntu \_ ; date \_ |
| HTTPS probe (A1), identity provider | pass / fail, Rauthy, date \_ |
| Members, languages, own profile, fees, Excel, announcements, public list and calendar (B1–B13) | pass / fail, notes \_ |
| Teams, invitations, scoped permissions, schedule (C1–C5) | pass / fail, notes \_ |
| Guardians (D1–D4) | pass / fail, notes \_ |
| Match day, planning, helper duty, push (G1–G7) | pass / fail, NDS import tried yes / no, notes \_ |
| Denial and sessions (E1–E3) | pass / fail, notes \_ |
| Sign-in, invitations, season and fees (H1–H8) | pass / fail, SMTP configured yes / no, notes \_ |
| Restart and reboot persistence (F1–F2) | pass / fail |
| Peak memory / swap / disk (F3) | \_ MB / \_ MB / \_ GB used |
| Monthly cost (F4) | CHF \_ |
| Backup and check (F5, optional) | done / skipped, size \_ MB, minutes \_; full restore tried yes / no |
| Limitations observed | \_ |
| Feature wishes heard | \_ (one [wish form](../concepts/product/post-pilot-triage.md#wish-form) each, no real people's data) |

M1 is accepted only when this table is filled from the real host; it never authorizes real member data (M2 gates stay
open).

> **Status 2026-12-09:** the owner accepted M1 on their report that every section passed ([ADR-0008 addendum 57](../decisions/0008-owner-decisions-2026-11-18.md)). This table was not filled; the host figures (F3, F4) and the optional backup check (F5) are still to be recorded in [#27](https://github.com/dkoller/OpenClub/issues/27).
