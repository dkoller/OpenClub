# Guide for club administrators

For members who run the club in the app. Each part needs its own permission; the *Administrator* role alone allows
nothing except protecting the last administrator. Everything is under *Administration* (its areas are buttons on a phone and tabs above the page on a laptop), which
opens on *Overview*, headed *Waiting for you*: open join requests, helper shifts of the next 14 days that still need people, fee periods with unpaid fees
and (with `EDIT_MEMBERS`) emails that could not be delivered, each with a button to the right section. An undelivered
email was refused by the mail server for about 16 hours; *Check address* opens that member under *Members*, then
*Dismiss* the card. The message is not sent again, and the list keeps them for 30 days. The treasurer's tasks are in the [treasurer guide](treasurer.md), the
coaches' in the [coach guide](coaches.md).

![Administration → Overview](images/admin-overview.png)

## Members (`EDIT_MEMBERS`)

*Administration* → *Members* shows the member list and form; the other member tasks have their own pages (*More
tasks*): *Invitations and accounts*, *Guardians*, *Club roles* (with `MANAGE_PERMISSIONS`), *Excel import and export*,
*Archive* and *Public member list*.

![Administration → Members: the list and the form](images/admin-members.png)

- **Find, add, edit:** *Search names*; each row shows the name and the member's teams (two columns on a laptop); tap a name to open the member. *New member* (above the list), then *Add member* with first and last name, date of birth and, for adults, email and
  phone; *Player* (with *Gender* if the club requires it). *Edit* starts from the current values and refuses to save
  if someone else changed the member meanwhile. In the form: *Show on public member list* (untick on objection) and
  *J+S person number* (digits only, used only for the coaches' J+S file).
- **An opened member** shows the stored fields, the sign-in and invitation state, then *Edit* and *Archive*; **Export all data (JSON)** answers a person's
  request for their data (recorded; give it only to the verified person).
- **Archive** (then *Confirm archive*; *Undo archive* right after) removes the member from lists, permissions, teams and
  guardianships, and cancels an open invitation. A member who signs in can be archived too: the sign-in ends at once
  (sessions, push on their devices, the account link). Administrators and you yourself cannot be archived. The *Archive* page lists archived
  members; *Reactivate* brings one back without former rights. Archived members are erased automatically after
  24 months; earlier erasure on request is done by the operator, or through the API by someone with `EDIT_MEMBERS` (the app has no
  button for it).

  ![Members → Archive](images/admin-members-archived.png)

- **Public member list** (page): exactly what visitors see on the signed-out page: adults by full name, children by
  first name and initial, without members who chose not to be listed.

  ![Members → Public member list](images/admin-members-public.png)

- **Excel:** download the member list as CSV, or import from *CSV UTF-8* (First name, Last name, Date of birth, and
  optionally Email, Phone, Gender, Player and Team). *Team* names one existing team (capital letters do not matter);
  an unknown name marks the row as having a problem, and imported members join their team. *Check file* previews
  every row; nothing is created until *Import N members*; existing members are never changed.

  ![Members → Excel import and export](images/admin-members-transfer.png)

## Invitations and sign-in

1. *Invitations and accounts*: find the member, *Create invitation*. When the club sends email, *Send by email* is ticked
   and the member gets the link with a short explanation; the link is also shown once here (valid seven days, works
   once), so you can send it through another channel you trust.
2. For a parent, tick their children under *Children this person becomes guardian of on accepting* (children without a
   guardian, those with the same last name first; *Show all children without a guardian* for other names) and confirm
   that you checked the relationship. Accepting the invitation makes the parent the guardian.
3. *Invite everyone without a sign-in* (only when the club sends email) emails an invitation to every adult member who
   does not sign in yet and has no open invitation, then shows how many were sent, already invited or without an
   address.
4. *Revoke invitation* cancels it. *Unlink account* disconnects a sign-in and ends the session at once; it needs
   `MANAGE_PERMISSIONS` and the *Administrator* role.

Minors and archived members cannot be invited. The invitation email tells people to register at the sign-in page
first if they have no sign-in yet.

![Members → Invitations and accounts](images/admin-members-invitations.png)

## Guardians

*Guardians* starts with *Children without a guardian*; *Add a guardian* next to a name selects that child. For any
other child, use *Find a minor*. Then *Find a guardian* (an adult member with a sign-in) and *Add as guardian*. You confirm
that you checked the relationship outside OpenClub. At most two per child. Guardianships end by themselves at the club's
adult age, on archiving or when the guardian's sign-in is unlinked. A guardianship gives no other permission.

![Members → Guardians](images/admin-members-guardians.png)

## Join requests (`EDIT_MEMBERS`)

*Join requests*: tick *Public application form is on* to show *Join the club* on the signed-out page. Each application is a card
with the person, the wished team, the contacts and the message. *Accept* creates the member (and puts them in the
wished team); *Decline* (then *Really decline and delete*) deletes the application. Unhandled applications are deleted after
60 days. When the club sends email, accepting an adult also emails them an invitation. For a child, accepting confirms
that you checked the relationship: a member who already signs in with the parent's address becomes the guardian at
once; otherwise the parent is created from the form (with their date of birth) and invited by email as guardian. The
list already says, before *Accept*, who would become the guardian: the member with that email address (and whether
they sign in already) or a new member created from the form. A child is only accepted with a known parent: when
several members share the address, or an older application has no date of birth for the parent and no member has the
address, *Accept* is not available; decline, or add the child under *Members* and link the guardian there. The parent is found by the email
address from the public form, so check the name shown; if it is wrong, accept and then remove them under *Guardians*,
or decline. The message after *Accept* names the parent member again and says what happened.

![Join requests](images/admin-join-requests.png)

## Teams (`MANAGE_TEAMS` club-wide)

On the *Team* page, *New team*, a name and *Add team* create a team; each team's page has *Manage team* (*Rename*; *Delete team* below it) and
*Members* (*Assign*, *Remove*). Deleting a team deletes its schedule.

## Fields and halls (`MANAGE_VENUES`)

*Administration* → *Fields and halls*: *Add* the club's fields and halls by name, *Rename* or *Delete* them. Deleting
one keeps its events, without the place. Coaches then pick a field or hall per event and double bookings are refused.

![Fields and halls](images/admin-venues.png)

## Permissions (`MANAGE_PERMISSIONS`)

*Who can do what* lists everyone who holds a permission, with each permission in plain words (a team permission
names its team). *Change* next to a name opens that member below. To give a permission to someone not yet listed, find
the member, choose what it *Applies to* (*Club* or one *Team*) and the *Permission*, then *Give permission*; *Revoke* removes one. A
change applies to the member's next action.

![Permissions](images/admin-permissions.png)

| Capability | Shown as | Allows |
| --- | --- | --- |
| `VIEW_MEMBER_DIRECTORY` | *See the member list* | Searching members by name |
| `EDIT_MEMBERS` | *Edit members* | Members, archive, guardians, invitations, import and export, join requests, J+S numbers |
| `VIEW_TEAMS` | *See teams* | Seeing teams, their members, schedules and statistics (club-wide or one team) |
| `MANAGE_TEAMS` | *Run teams* | Managing teams, schedules, shifts, squads, attendance, J+S files, coach messages and team announcements, and reading active team members' contacts (club-wide or one team; for one team, adding only members in no team yet or in another team they run) |
| `MANAGE_PERMISSIONS` | *Manage permissions* | Granting and revoking permissions, club roles and settings; with the *Administrator* role also unlinking sign-ins |
| `MANAGE_FEES` | *Manage fees* | Fees, QR-bill payment details and helper duty (club-wide only) |
| `POST_ANNOUNCEMENTS` | *Post announcements* | Announcements to the whole club (club-wide only) |
| `MANAGE_VENUES` | *Manage fields and halls* | The club's fields and halls (club-wide only) |

The first administrator holds every club-wide capability from the start. *Club roles* lists the current
*Administrators* (*Change role* selects one); *Find member* below picks anyone else. It switches a member between
*Member* and *Administrator*; the last administrator cannot be demoted.

![Members → Club roles](images/admin-members-roles.png)

## Announcements (`POST_ANNOUNCEMENTS`)

On *Start*, *New announcement*, then choose *For* (the whole club or a team you manage), *Title*, *Text*, optionally *Show until* (default 60
days), then *Post*. Announcements are deleted 6 months after their show-until date.

## Club settings (`MANAGE_PERMISSIONS`)

One card per setting, each with its own save button that is enabled once you change something: *Club name*, *Player
gender rule* (*Require gender for players*) and *Adult age* (13 to 25, default 18; raising it is refused while members
who would become adults lack email or phone).

*Colours, style and logo* makes the app look like your club, for members and on the sign-in page. Pick the *Club colour* (the
colour of buttons and links): a colour on which white text would be hard to read is refused, with a sample button to
judge it. The *Accent colour* is for the stripe under the header, the current tab, and highlights such as today's plan, active filters, badges and progress bars; without
one of its own it is the club colour (*Same as club colour* takes it back). Any
colour works, and the text on it turns black or white as needed. *Headings* can be the standard font or a slab serif (Zilla Slab), and *Buttons* slightly or fully rounded; the samples show it before you save. *Save look* saves colours and style together, *Default look* goes back to the standard look. *Logo* takes a PNG or JPEG of at most 200 KB (no
SVG); it shows at the top left beside the club's name. *Remove logo* takes it away. The logo is loaded by every visitor on every first visit, so keep the file small (a few tens of KB is plenty for a 32 px high header; the limit is 200 KB).

![Settings](images/admin-settings.png)

## What the operator does instead

Server problems, permanent deletion on request, recovery of a lost sole administrator and backups are for the
operator ([operator guide](../operations/operator-guide.md)).
