# OpenClub guides

One guide for each kind of person who uses a club's OpenClub, and a separate one for the person who runs the server.
Button and field names are the English ones; the app also speaks German, French and Italian (the DE/FR/IT/EN choice in the header, or *Family* → *My profile* → *Language of the app*).

> **Fictional data only.** OpenClub is in a synthetic-data test phase. Do not enter real people's names, birth dates,
> addresses or phone numbers until the club's privacy approval is complete (see the [README](../../README.md)).

| You are … | Read |
| --- | --- |
| A member, or a parent of a young player | [Members and parents](members-and-parents.md) |
| A coach or team manager (`VIEW_TEAMS` / `MANAGE_TEAMS`) | [Coaches and team managers](coaches.md) |
| The treasurer (`MANAGE_FEES`) | [Treasurer](treasurer.md) |
| A club administrator (members, permissions, settings) | [Administrators](administrators.md) |
| The person who installs and runs the server | [Operator guide](../operations/operator-guide.md) (not for club members) |

Most people hold more than one role: a coach is usually also a parent. Each guide describes only its own tasks.

The pictures in these guides show the fictional demo club *FC Musterfeld* in English. They are taken automatically
from the running app after every change that passes the browser tests, so they match the current version; see
[documentation maintenance](../contributing/documentation.md#screenshots-in-the-guides). **[Every screen](screens.md)** shows all pages in one place.

## Finding your way (everyone)

The app shows one page at a time. At the top are the club's name (back to *Start*), the language (DE/FR/IT/EN, for this
device; also under *Family* → *My profile*) and *Sign out*.
The main menu sits at the bottom of a phone screen and on the left of a computer screen. Entries you cannot use are
not shown at all, and the server checks every action again.

| Page | What it is for | Who sees it |
| --- | --- | --- |
| *Start* | *Things for you to do* (events that still need your answer or your child's, with *Yes*, *No*, *Maybe*), a free seat to book, the next 7 days, announcements | Everyone |
| *Schedule* | The next eight weeks by day, *Called up* for matches, and *When fields and halls are booked* (the week plan) | Everyone |
| *Family* | *My profile*, *My children*, *Absences*, *Fees* (with helper shifts), *Calendar subscription*, *Email notifications* (with push) | Everyone; *My children* only for guardians |
| *Team* | *Next events*, *Helpers missing*, the teams and each team's *Schedule*, *Members* and *Statistics* | Coaches and team managers |
| *Administration* | *Overview* (*Waiting for you*), *Members*, *Join requests*, *Fees*, *Fields and halls*, *Permissions*, *Settings* | Only the sections a person has a permission for |

Every page has its own address, so the browser's back button and bookmarks work. On a phone, wide lists show one card
per row instead of a table.

**On the home screen:** in the phone's browser choose *Add to Home Screen* (Safari: share button; Chrome: menu). The
club page then opens like an app with its own icon. On an iPhone this is also needed for push notifications.

## Signing in (everyone)

Choose *Sign in*. You are sent to the club's sign-in service, then back to the club page. The first time, choose
*Register* there (if the club offers it): the sign-in service emails you a link to set your password. Then open your
invitation link (from the club's email, or as the club gave it to you) again and sign in. If it says *This account is
not yet a club member*, your account works but no member record is linked to it: ask the club for an invitation, or
paste one you received into *Accept an invitation*. If you are new and the club offers it, *Join the club* is on that
page too. *Sign out* ends your session on this device.

<img src="images/public-signed-out.png" alt="Signed out: the start page with Sign in" width="300"> <img src="images/public-not-member.png" alt="Signed in, but not yet a member: Accept an invitation" width="300">

## Privacy in short

- Contacts (email, phone, birth date) are shown only to people the club explicitly allowed. A child's coaches see the
  child's own email and phone, if stored, and the parents' name, email and phone. The one exception is carpooling: a driver and the people they carry see each
  other's phone.
- Children appear to other members as first name and surname initial.
- An absence shows as *No*; its optional note is seen only by the team's coaches and assistants (and those with access to all teams), the member and, for a child, both parents, never by other members. The member administration can read it only in a member's data export, and each export is recorded.
- Every contact read by a coach, every data export and every change to member data is recorded (identifiers only).
- Questions about your data go to the club; the operator or the member administration handles permanent deletion.
