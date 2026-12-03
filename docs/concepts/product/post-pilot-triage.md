# Feature wishes: triage for after the pilot (#31)

Status 2026-12-03. A proposal for the owner, not a decision: nothing here is scheduled. [#31](https://github.com/dkoller/OpenClub/issues/31)
asks that further features be chosen **from pilot evidence**, each as its own issue. The pilot (#28) has not run yet,
so this page does three things: it lists the wishes on record with what is already built, it says which pilot
evidence would justify each one, and it sets out how wishes from the pilot become issues.

Much of the original "later" list was built before the pilot by owner choice (events, attendance, fees with QR bills
and bank files, announcements, helper shifts, calendar feeds, email and push, absences, rides, join requests, the
J+S export; [ADR-0008](../../decisions/0008-owner-decisions-2026-11-18.md) addenda 12–44, listed in #31). The
[MVP non-goals](mvp.md#explicitly-out-of-the-first-slice) that remain are below.

## How a wish becomes an issue

During the walkthrough and the pilot, note each wish on the [wish form](#wish-form) below. Then the owner opens an
issue for a wish only when it passes all four checks:

1. **Who and how often:** a named role in the pilot club needs it for a recurring task (weekly beats yearly), not
   "it would be nice".
2. **Today's workaround hurts:** what they do now (WhatsApp, Excel, paper) and what that costs them.
3. **Top tasks stay fast:** it does not slow answering an event, seeing the week, rides, helpers or announcements;
   it lives where its users already are (a coach feature on the team page, not on everyone's start page).
4. **Privacy and cost are known:** which personal data it touches (sensitive data such as health never without a privacy
   decision under #12), any paid service, and the rough size (S up to a few days, M about a week, L more).

The issue states the evidence, the size, the API change for owner approval, and what it makes worse.

## Candidates, if the pilot asks for them

| Wish | What exists today | Pilot evidence that would justify it | Size | Privacy, cost, risk |
| --- | --- | --- | --- | --- |
| Match results (score after a game, season list on the team page) | Matches with squads and actual attendance; no score | Coaches or parents ask for results in the app rather than the federation's site | S–M | Low; no personal data beyond what squads show |
| League tables and fixtures from the federation (e.g. clubcorner for football) | J+S/NDS export only | The pilot's sport has an accessible federation API and the admin types fixtures twice | M–L | Depends on federation access terms; external dependency that can break |
| Tournaments (a day with many games, groups, times) | One event per tournament, with squad and rides | Coaches run several tournaments a season and miss a game plan | M–L | Low; large UI change on the event page |
| Trial training (*Schnuppertraining*) sign-up | Public join form (an application to become a member) | Teams get trial players often and track them by hand | M | Public form collecting children's data: needs the same limits as join requests (#12) |
| Waiting list for full teams | None; applications wait until accepted | Teams are full and the admin keeps a list elsewhere | S–M | Low |
| Accounting export (paid fees as a CSV for Banana or Bexio) | Fees, payments, bank file import; no bookkeeping export | The treasurer retypes payments into the bookkeeping | S | Low; an export of what the treasurer already sees |
| Polls (non-binding: date finding, kit choice) | None | Coaches or the board run polls in WhatsApp weekly | M | Low if non-binding; binding votes see "Not planned" |
| Club documents (statutes, regulations, forms) | Links can go in announcements | Members cannot find statutes or forms | S (links) – M (files) | Files need storage, backups and access rules; links first |
| Equipment and jersey loans | None | The club loses kit or tracks loans in Excel | M | Low |
| Other nonprofit uses (music society, choir) | Single-club design fits; wording is sports-specific | A second, non-sports club wants to pilot | M | Wording and fields per kind of club; after the first pilot |

## Not planned (conflicts with decisions or carries risk the gain does not outweigh)

| Wish | Why not | What covers the need instead |
| --- | --- | --- |
| Online payment (TWINT, card) | Payment provider contracts, fees and holding money; the owner keeps OpenClub free of paid dependencies | Swiss QR bills and the bank file import |
| Full accounting | A different product; good Swiss tools exist | The accounting export above |
| Two-way chat | Moderation, safeguarding of minors and retention rules; members already use other channels | Coach messages on an event, announcements, phone numbers between driver and passengers |
| Health and injury records | Sensitive personal data under the revised FADP (nDSG); needs a privacy decision and stronger protection | An absence with a short note |
| Photo galleries | Images of minors, consent per photo, storage cost | The club's existing website or channels |
| Binding votes for the general assembly | Legal weight under Swiss association law (Art. 66 ZGB) and verification of voters | Non-binding polls, if wanted |
| Several clubs per installation, umbrella federations | One club per installation ([ADR-0005](../../decisions/0005-single-club-installation.md)) | One installation per club |
| Native iOS and Android apps | Store accounts, review and two more code bases | The installable web app with push notifications |

"Not planned" is not "never": the owner can reopen any of them with evidence and an explicit decision.

## Wish form

Copy into the walkthrough notes or an issue; one per wish, no personal data of real people.

```text
Wish:                         (one sentence: what someone wants to do)
Who:                          (parent / player / coach / treasurer / administrator / board)
How often:                    (weekly / monthly / per season / yearly)
What they do today:           (workaround and what it costs them)
Evidence:                     (heard from whom, how many people, during which walkthrough step)
Would it slow a top task?:    (no / yes: which)
Personal data touched:        (none / names / contacts / children / health …)
Paid service needed?:         (no / yes: which, cost)
```
