# Privacy checklist: Security

The constitution's privacy principle for this area. Each answer names the scenarios that prove it (`US1-2` here,
`021 US1-3` in another spec) or starts with `Not applicable:`. `dev/check-spec-tests.py` checks the references.

- [x] **Personal data**: Sessions (hashed handles, with a rough device name, when they were created and last used; decision 85), the account's last sign-in time, sign-in identities and the audit trail (identifiers only). → US2-1, US3-3
- [x] **Who reads it**: Every protected read needs an active verified member and the explicit permission. The exception is the account's own sign-in data (`/auth/me`, `/me/sessions`), which any signed-in account reads and ends for itself only, member or not (spec 004). → US3-1, US3-2, US2-2
- [x] **Minors**: Every read that names people masks minors and gives contacts only to granted roles. → US4-1, US4-2
- [x] **Retention and erasure**: Sessions end on sign-out and expire; audit events go after 12 months. → US2-3, 021 US1-1
- [x] **Export**: Not applicable: sessions and logs are not part of the member export.
