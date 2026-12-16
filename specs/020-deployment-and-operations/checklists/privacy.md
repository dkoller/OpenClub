# Privacy checklist: Deployment and operations

The constitution's privacy principle for this area. Each answer names the scenarios that prove it (`US1-2` here,
`021 US1-3` in another spec) or starts with `Not applicable:`. `dev/check-spec-tests.py` checks the references.

- [x] **Personal data**: Backups of the whole database and the operator's audit trail. → US2-1, US3-4
- [x] **Who reads it**: Only the operator, on the server; backups are encrypted to a key kept off the server. → US2-1, US3-4
- [x] **Minors**: Not applicable: operations treat all members alike.
- [x] **Retention and erasure**: Production backups roll over 30 days (controller decision C11), so an erasure reaches them by expiry. → 021 US1-2
- [x] **Export**: Not applicable: operations.
