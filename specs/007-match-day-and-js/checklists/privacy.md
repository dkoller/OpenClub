# Privacy checklist: Match day and J+S

The constitution's privacy principle for this area. Each answer names the scenarios that prove it (`US1-2` here,
`021 US1-3` in another spec) or starts with `Not applicable:`. `dev/check-spec-tests.py` checks the references.

- [x] **Personal data**: Call-ups, recorded presence and J+S person numbers. → US1-1, US2-1, US2-4
- [x] **Who reads it**: Only the team's managers; each called player or guardian sees only their own call-up. Team managers see J+S numbers only in the file, and every download is logged for each person in it; member editors and the member themself also read the number (001, 004). → US1-3, US2-2, US2-3, 001 US3-2
- [x] **Minors**: Minors appear by first name and initial. → 019 US4-1
- [x] **Retention and erasure**: Presence is kept 10 years with its event; squads are deleted after 24 months; erasure removes both. → US2-5, 021 US1-4
- [x] **Export**: The J+S number, recorded presence and call-ups are part of the member export. → 001 US3-3
