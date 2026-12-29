# Privacy checklist: My profile

The constitution's privacy principle for this area. Each answer names the scenarios that prove it (`US1-2` here,
`021 US1-3` in another spec) or starts with `Not applicable:`. `dev/check-spec-tests.py` checks the references.

- [x] **Personal data**: The member's own record, contacts and their sign-ins (device names). → US1-1, US2-1
- [x] **Who reads it**: Only the member themselves. → US1-1, US2-1, EC-2
- [x] **Minors**: Not applicable: a minor's profile is changed by the guardian (016).
- [x] **Retention and erasure**: Ending a sign-in deletes it at once; expired sign-ins are deleted by the cleanup job. → US2-1, 021 US1-6
- [x] **Export**: The profile is part of the member export. → 001 US3-3
