# Privacy checklist: Members

The constitution's privacy principle for this area. Each answer names the scenarios that prove it (`US1-2` here,
`021 US1-3` in another spec) or starts with `Not applicable:`. `dev/check-spec-tests.py` checks the references.

- [x] **Personal data**: Names, birth date, email, phone, gender (optional), player flag, J+S number, public-list choice of every member. → US1-1, US2-3, US2-4
- [x] **Who reads it**: Editors read everything; directory readers names and teams only; other members names only. → US1-1, US3-1, EC-2, EC-4
- [x] **Minors**: A minor's private fields show only on request to editors; the public list masks minors. → US3-2, 017 US3-1
- [x] **Retention and erasure**: Archived members are erased after 24 months, or earlier by an editor through the API or by the operator command, leaving one identifier-only event. → US5-1, US5-2, 021 US1-2
- [x] **Export**: The member's JSON export holds their own stored data, and every export is logged. → US3-3, US3-4
