# One-host synthetic M1 demo on Infomaniak (operator runbook)

**Synthetic data only.** This runbook deploys the hosted M1 demo ([#27](https://github.com/dkoller/OpenClub/issues/27),
[#28](https://github.com/dkoller/OpenClub/issues/28)) on one Infomaniak VPS: the club app, PostgreSQL, the Rauthy
identity provider and the Caddy TLS ingress. The owner chose Infomaniak and decided that the demo needs **no backups
for now** ([ADR-0008 addendum 6](../decisions/0008-owner-decisions-2026-11-18.md)): losing the VPS loses the demo data,
which is acceptable only because every record is fictional. An optional encrypted backup and restore
([Backups](#backups-optional)) is there for upgrades, moving to a new server and the recovery drill. Never enter real
member data.

## 1. Choose and order the server

Infomaniak **VPS Lite** (hosted in Switzerland, unmanaged, root access, Linux of your choice). Prices on
[infomaniak.com/en/hosting/vps-lite](https://www.infomaniak.com/en/hosting/vps-lite), checked 2026-11-19, monthly
billing, 10% less when paid yearly:

| Plan | vCPU | RAM | Disk | CHF/month | Fit |
| --- | --- | --- | --- | --- | --- |
| VPS Lite 2 GB | 2 | 2 GB | 40 GB | 5.40 | Too small: the JVM API, PostgreSQL and Rauthy together need more |
| **VPS Lite 4 GB** | **2** | **4 GB** | **60 GB** | **7.20** | **Recommended** for the synthetic demo |
| VPS Lite 4 GB, 4 vCPU | 4 | 4 GB | 80 GB | 9.00 | Only if the 2 vCPU plan proves slow under the browser workflows |

*Status 2026-12-09: the owner reports CHF 20 per month in practice and raised the approved cap for the demo to CHF 20 ([ADR-0008](../decisions/0008-owner-decisions-2026-11-18.md) decision 108); the plan below is the original estimate.* CHF 7.20 is about €7.70, inside the approved ≤ €10/month ([ADR-0007](../decisions/0007-owner-decisions-2026-11-17.md)),
plus the domain (yearly). Record the actual invoice amount in #27; this table is not cost evidence. VPS Lite has no
availability SLA and no snapshots (VPS Cloud has both, from about CHF 38/month); for a synthetic demo without backups
that is acceptable. Upgrading Lite to Cloud is a manual, irreversible migration.

Pick **Ubuntu 24.04 LTS** and an SSH key at ordering. In the Infomaniak Manager firewall for the VPS, allow inbound
TCP 22 (SSH, ideally only from your address), 80 and 443; nothing else.

## 2. DNS

Create two A records (and AAAA if the VPS has IPv6) pointing to the VPS, for example:

- `club.example.ch` for the app (`OPENCLUB_DEMO_HOST`)
- `id.example.ch` for Rauthy (`OPENCLUB_ID_HOST`)

Both must resolve before the first start: Caddy requests public ACME certificates for both names.

## 3. Settings file

All per-server settings live in one YAML file, **`/etc/openclub/demo.yaml`**; no script takes a hostname or path on
the command line. Start from the commented template [`demo.example.yaml`](../../dev/deployment/demo.example.yaml):

```yaml
clubHost: club.example.ch        # the app
idHost: id.example.ch            # Rauthy
adminEmail: you@example.ch       # the Rauthy administrator
envDirectory: /opt/openclub-demo-env   # optional; where the generated secrets go
clubName: Demo Club              # optional; the club created by bootstrap-demo-club.sh
# email:                         # optional; Rauthy email through an Infomaniak mailbox
#   sender: noreply@example.ch
#   app: true                    # optional; the app's own emails (invitations) through the same mailbox
```

It holds **no secrets**: passwords and keys are generated into `envDirectory`. Every script validates it first
(`python3 dev/deployment/demo-config.py check`), and an unknown key or invalid value stops it instead of falling back to
a default. A setting written twice is an error too, and `envDirectory` may only contain letters, digits, `.`, `_`, `-`
and `/` (it is written into the `.env` file and used as a Compose mount). To keep the file elsewhere, set `OPENCLUB_DEMO_CONFIG=/path/to/demo.yaml` for every command.

## 4. Deploy with one command

As root on the VPS:

```sh
apt-get update && apt-get -y install git
git clone https://github.com/dkoller/OpenClub.git /opt/openclub && cd /opt/openclub
install -d -m 0755 /etc/openclub && cp dev/deployment/demo.example.yaml /etc/openclub/demo.yaml
nano /etc/openclub/demo.yaml          # set clubHost, idHost, adminEmail (and optionally the rest)
bash dev/deployment/deploy-demo.sh --synthetic-only
```

[`deploy-demo.sh`](../../dev/deployment/deploy-demo.sh) does, in order:

1. installs the base packages (it needs them to read the settings file), automatic security updates (`unattended-upgrades`), then validates the settings file and installs Docker Engine with the Compose
   plugin from Docker's official repository;
2. enables the host firewall (`ufw`) for SSH, 80 and 443 only;
3. checks that both names resolve to this server's public IPv4 address, so Caddy does not burn ACME attempts;
4. generates the secrets once with [`generate-demo-env.sh`](../../dev/deployment/generate-demo-env.sh) into
   `envDirectory` (owner-only `.env`, nothing printed; an existing directory is reused, never replaced, and must match
   the hostnames in the settings file);
5. starts Rauthy and Caddy first and waits up to three minutes until the identity provider answers over HTTPS (the
   API checks it there; without it nobody could sign in). On its first start Rauthy creates its administrator and the `openclub`
   client with its exact callback; the script stores the client secret Rauthy generated in the env file
   ([`fetch-demo-client-secret.sh`](../../dev/deployment/fetch-demo-client-secret.sh), Rauthy's bootstrap accepts no
   preset secret);
6. builds and starts all five services (`unless-stopped`; only Caddy publishes 80/443), retrying once while the
   certificates are issued;
7. runs the read-only HTTPS and OIDC probe ([`verify-synthetic-https-demo.sh`](../../dev/verify-synthetic-https-demo.sh)).

Rerunning the script is safe and is also how you update (see below). For any other Compose command use the wrapper,
which reads the settings file and picks the right files and env: `bash dev/deployment/demo-compose.sh ps` (or `logs api`,
`restart web`, `down`).

## 5. Email for Rauthy and the app (Infomaniak mailbox)

Rauthy sends password-reset and notification emails. Create a mailbox in the Infomaniak Manager (for example
`noreply@example.ch`), set it as `email.sender` in `/etc/openclub/demo.yaml` (add `app: true` under `email:` so the app
sends its own emails through it too, see below), then:

```sh
read -rs MAILBOX_PASSWORD && printf '%s' "$MAILBOX_PASSWORD" |
  bash dev/deployment/configure-demo-email.sh --synthetic-only
unset MAILBOX_PASSWORD
bash dev/deployment/deploy-demo.sh --synthetic-only
```

This stores Infomaniak's documented submission settings (`mail.infomaniak.com`, port 465, implicit TLS, username = full
address; the sender is the same address, as Infomaniak requires) and the password, which is read from standard input and
never printed. From then on the wrapper adds [`compose.rauthy-email.demo.yaml`](../../compose.rauthy-email.demo.yaml).
**Rauthy exits at startup if it cannot reach or log in to the SMTP server**, so a wrong password stops sign-in for the
whole demo: check `demo-compose.sh … logs rauthy`, rerun `configure-demo-email.sh` with the right password and deploy
again. Without this step everything works except outgoing email; the administrator then resets passwords in the
Rauthy admin UI.

**The app's own emails** (invitations by email, notifications, *Helpers wanted*) are off unless `email.app: true` is
set before running `configure-demo-email.sh`; the script then also writes the `OPENCLUB_SMTP_*` settings for the same
mailbox, and [`compose.https.demo.yaml`](../../compose.https.demo.yaml) passes them to the API (empty values keep
email off). To turn it off again, remove `app: true`, rerun the script and deploy. The seeded members have
`@example.invalid` addresses that can never receive mail: emails to them bounce back to the mailbox, or, if Infomaniak
refuses them outright, appear in Administration under *Waiting for you* as not delivered. Test with a member whose
address you read yourself (walkthrough H7). This is still synthetic data only: no real member's address goes in.

With email, Rauthy also lets members **create their own sign-in** (owner decision 89): its sign-in page shows
*Register*, Rauthy emails a link to set the password, and the new account sees nothing of the club until it accepts
an invitation. Without email, registration stays closed and accounts are created in the Rauthy admin UI.

### Push notifications for the app (optional)

Add the push services the app may call to `/etc/openclub/demo.yaml` (the hostnames live in the config, not in
commands):

```yaml
push:
  hosts:
    - fcm.googleapis.com                  # Chrome, Edge and Android
    - updates.push.services.mozilla.com   # Firefox
    - .push.apple.com                     # Safari and iPhone home-screen apps
    - .notify.windows.com                 # older Edge on Windows
```

Then, with the stack running:

```bash
bash dev/deployment/configure-demo-push.sh --synthetic-only
bash dev/deployment/demo-compose.sh up -d api
```

The script creates the VAPID key pair with the app's own command inside the API container, writes it with the
contact (`adminEmail`) and the hosts to the private `.env` and prints no key. A rerun keeps the keys (new keys would
make every phone subscribe again) and only updates the hosts. The server sends only empty pushes; phones fetch the
text from the app. Outbound HTTPS to those hosts must be allowed by the server's firewall.

## 6. First club and administrator

1. Sign in to Rauthy at `https://id.example.ch/auth/v1/admin` with `RAUTHY_ADMIN_EMAIL` and `RAUTHY_ADMIN_PASSWORD` from
   `.env` in your `envDirectory` (default `/opt/openclub-demo-env`), and create the synthetic user who will be the club administrator (or use the Rauthy
   administrator).
2. Sign in to `https://club.example.ch` as that user. The page says the account is not yet a club member. Open
   `https://club.example.ch/api/v1/auth/me` and copy `accountId`.
3. Create the club with the restricted operator bootstrap ([single-club operations](single-club.md#operator-only-first-club-bootstrap-pre-production)),
   run inside the API container with fictional administrator details:

   ```sh
   bash dev/deployment/bootstrap-demo-club.sh --synthetic-only <accountId>     # club name: clubName in demo.yaml
   ```

4. Reload the club page: the administrator sees the administration in DE/EN/FR/IT.

## 7. Fictional demo data (optional)

```sh
bash dev/deployment/seed-demo-data.sh --synthetic-only
```

Adds, as a unihockey club, four teams (Junioren U14, Junioren U18, Damen 1, Herren 1) and 19 invented members across age groups (minors with
and without contacts, adult players, adult non-players in two teams, a member in no team), all with `example.invalid` addresses and
`+41 000` placeholder numbers, ages relative to today. It also adds, relative to the day it runs (club time zone):

- three weekly trainings and one match per team in the next three weeks (16 dates; the weekdays depend on the seed
  day), with some Yes / No / Maybe answers and the rest open;
- one absence (Luca Frei, Junioren U14) on the day of the second U14 training;
- at the U14 home match five days ahead: a full *Kiosk* shift, a *Kuchenstand* shift with 2 of 3 places free, and two
  rides by adult U14 members (Daniel Roth, 2 of 3 seats free; Martina Wyss, full). Lea Brunner has said Yes;
- one open join request (Patrick Baumann for his child Mila, Junioren U14), so *Waiting for you* is not empty.

A guardianship needs a guardian with a login, so the seed cannot create one: the walkthrough (D1, D2) invites Sandra
Gerber as `parent@…` and makes her guardian of Lea Brunner (U14) and Nico Brunner (U18); the Start and Schedule
pages for that parent then show both children, missing answers and the ride offer.

It runs in one transaction and refuses any database that is not
a freshly bootstrapped club (members: administrators only, exactly one of whom signs in; an extra administrator
who cannot sign in is fine, because the app cannot archive or erase administrators), so a second run stops with an
error and changes nothing, and it cannot touch an installation in use. Seed rows are not in the audit
trail. Grants are left to the walkthrough: give permissions in the UI, then invite members (with Rauthy email they
register themselves on Rauthy's sign-in page; without it, create their accounts in the Rauthy admin UI first).

### Club colours and logo for a demo (optional)

To show a club what OpenClub would look like as its own app, add a `look:` section to `/etc/openclub/demo.yaml` and
apply it (after section 6, and again after every change):

```yaml
look:
  colour: "#13559d"            # main colour; white text on it must reach 4.5:1
  accent: "#fbd314"            # optional accent (header stripe, current tab, badges); any colour; without it the club colour
  heading: slab                # optional: standard (default) or slab (Zilla Slab headings)
  buttons: pill                # optional: standard (default) or pill (fully rounded buttons)
  logo: /etc/openclub/club-logo.png   # PNG or JPEG, at most 200 KB, copied to this server
```

```sh
bash dev/deployment/apply-demo-look.sh --synthetic-only
```

It does what an administrator can do under *Administration* → *Settings* → *Colours, style and logo*, with the same checks
(no SVG; an unreadable club colour is refused; the accent may be any colour). The logo shows publicly, also on the sign-in page: use a real club's crest
only with its consent and only for the demo, and never commit it to this repository. Remove the `look:` section and
rerun the script to go back to the default colours, style and no logo.

## 8. Verify and record evidence

The deploy script already ran the HTTPS probe. Measure resources with:

```sh
COMPOSE_PROJECT_NAME=openclub-demo bash dev/measure-synthetic-compose.sh --synthetic-only
```

Then work through the [M1 acceptance walkthrough](m1-acceptance-walkthrough.md) (members, teams, scoped permissions,
invitations, guardians, the four languages, restart and reboot, resources and cost) and copy its results table into
#28; the [M1 evidence checklist](m1-resource-evidence.md) explains what counts as evidence.

## Backups (optional)

One command writes one encrypted file with everything a new server needs: the app database, Rauthy's data (accounts
and passkeys) and the private env directory with the generated secrets. Because it holds those secrets, it is always
encrypted, with [age](https://age-encryption.org) to a public key from the settings file; the private key never goes
on the server. TLS certificates are not included: Caddy requests new ones.

1. **Once, on your own computer:** `age-keygen -o openclub-demo-backup.key` (install `age` from your package manager).
   Keep that file safe and offline (a password manager or an encrypted USB stick): without it no backup can be read,
   and whoever has it can read every backup. `age-keygen -y openclub-demo-backup.key` prints the public key.
2. **In `/etc/openclub/demo.yaml`:**

   ```yaml
   backup:
     directory: /var/backups/openclub
     recipient: age1…              # the public key from step 1
   ```

3. **Back up** (rerun `deploy-demo.sh` once first if it has not installed `age` yet). Sign-in pauses for a few seconds
   while Rauthy is stopped for a consistent copy:

   ```sh
   bash dev/deployment/backup-demo.sh --synthetic-only
   ```

   It prints the file name, `openclub-demo-<UTC time>.tar.age` in that directory (owner-only). **Copy it off the
   server**, for example `scp root@club.example.ch:/var/backups/openclub/openclub-demo-*.tar.age .` from your computer;
   a copy on the same disk does not survive losing the VPS. Delete old files yourself. The command takes no secret, so
   it can also run from cron.
4. **Check a backup** without touching the demo: it decrypts the file and restores the database into a throwaway
   container without network, then prints the schema version and the number of tables, clubs and members.

   ```sh
   bash dev/deployment/restore-demo.sh --synthetic-only --check /var/backups/openclub/openclub-demo-….tar.age \
     < openclub-demo-backup.key
   ```

   Pipe the key from your computer instead of copying it to the server, for example
   `ssh root@club.example.ch 'cd /opt/openclub && bash dev/deployment/restore-demo.sh --synthetic-only --check /var/backups/openclub/openclub-demo-….tar.age' < openclub-demo-backup.key`.
5. **Restore onto a new server** (lost VPS, or moving): set up the server as in sections 1 to 3 with the **same**
   hostnames and DNS pointing to it, copy the backup there, then deploy from it instead of generating new secrets:

   ```sh
   bash dev/deployment/deploy-demo.sh --synthetic-only --restore /root/openclub-demo-….tar.age < openclub-demo-backup.key
   ```

   It refuses if the server already has a demo (an env directory or demo volumes), so nothing is overwritten. Members
   sign in again with their existing accounts and passkeys (the restore drops the app's sessions, so none ended after
   the backup can come back). Everything written after the backup is lost.

CI runs all of this on every change to the kit: backup, check, a wrong key refused, a restore onto an existing demo
refused, and a restore onto an empty "new server" whose Rauthy then serves sign-in again. It is still synthetic data
only; real member data needs the M2 gates (off-site storage, retention, a witnessed restore).

## Updating

```sh
cd /opt/openclub && git pull
bash dev/deployment/backup-demo.sh --synthetic-only     # optional, see Backups
bash dev/deployment/deploy-demo.sh --synthetic-only
```

Database migrations run when the API starts ([upgrade and rollback](upgrade-and-rollback.md)) and cannot be undone.
If a migration fails, go back to the backup taken just before: check out the previous version, run
`bash dev/deployment/demo-compose.sh down -v` (this **destroys the demo's data and Rauthy accounts** on this server),
move `envDirectory` aside, and deploy with `--restore` as in step 5 of [Backups](#backups-optional). Without a backup the
only way back is that fresh start without `--restore`, with new secrets and no data.

**Changing the hostnames** in `demo.yaml` later needs that fresh start too: the Rauthy client and issuer are tied to the
names. Run `demo-compose.sh down -v`, delete `envDirectory`, update DNS and the settings file, and deploy again; the
script refuses to reuse secrets generated for other names.

## Running it from GitHub (optional)

The workflow *Deploy to acceptance VPS* (`.github/workflows/deploy-acpt.yml`) reaches the server over SSH with the
repository secrets `ACPT_VPS_HOST` and `ACPT_VPS_SSH_KEY` (user `ubuntu` with sudo). Every green push to `main`
deploys. The server checks out exactly the run's commit (not whatever `main` is by then), and after a deploy or reset the
run checks that the web's `/version.json` and the API's `/api/version` both report that commit and fails otherwise;
then a browser signs in to the live demo as a member, reads the club and the member's events and signs out
([`live-demo.spec.js`](../../dev/auth-e2e/live-demo.spec.js), read-only). That last check needs a fictional member
account once: invite a fictional member to an address you can read (for example a `+demo` alias of your own), accept
the invitation by registering in Rauthy with a password, then add the address and password as the repository secrets
`OPENCLUB_LIVE_TEST_EMAIL` and `OPENCLUB_LIVE_TEST_PASSWORD` (*Settings* → *Secrets and variables* → *Actions*). Until
both exist, the run only warns that the check did not run; the run page also shows the live build. (From #598 on 2026-12-12 until this check was added, the
workflow's script sat under the wrong key, so runs passed without deploying anything.) Under *Actions* → *Deploy to
acceptance VPS* → *Run workflow* you can pick:

- **deploy**: update to `main` (the same as a push).
- **reset**: `demo-compose.sh down -v`, which **deletes all demo data and every Rauthy account**, then a fresh deploy.
  The other generated secrets stay. The Rauthy administrator (`adminEmail`) gets the password from the repository
  secret `DEMO_RAUTHY_ADMIN_PASSWORD` (14 to 128 letters, digits or simple symbols; no spaces, quotes, `$`, `\` or
  `#`), because the log of this public repository must not show a generated one. Without that secret the run stops
  before deleting anything.
- **setup-club** with `account_id`: section 6 step 3, the demo data of section 7 and the colour and logo, in one run.
  Sign in to the club once first and copy `accountId` from `/api/v1/auth/me`.

After a reset: sign in to the club with the Rauthy administrator, copy `accountId`, run **setup-club**, reload.

## Troubleshooting

- **DNS check fails:** the A records are missing or not yet propagated; `getent ahostsv4 club.example.ch` must show
  the VPS address. Wait, or fix the records.
- **Settings rejected:** `python3 dev/deployment/demo-config.py check` names the key; fix `/etc/openclub/demo.yaml`.
- **Start does not become healthy:** `bash dev/deployment/demo-compose.sh ps` and `… logs demo-https`
  for certificate errors (ports 80/443 closed in the Infomaniak firewall?), `… logs api` for OIDC
  errors (the identity certificate not issued yet: rerun the deploy script after a minute).
- **Rauthy keeps restarting after email setup:** wrong mailbox password or address; see section 5.
- **Sign-in to the club fails with an invalid client:** the client secret in `.env` does not match Rauthy's (for example
  after deleting only the Rauthy volume). Set `OPENCLUB_OIDC_CLIENT_SECRET=pending-` in `.env` and rerun the deploy
  script, which fetches it again.

## What this kit does not do

No scheduled or off-site backups (the optional backup is started and copied off by hand), no monitoring or alerting,
no real-data approval. M2
(real member data) needs the backup, restore drill, recovery and privacy gates in [#12](https://github.com/dkoller/OpenClub/issues/12),
[#26](https://github.com/dkoller/OpenClub/issues/26) and [#180](https://github.com/dkoller/OpenClub/issues/180).
