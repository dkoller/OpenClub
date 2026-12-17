# Privacy checklist: Absences and calendar

The constitution's privacy principle for this area. Each answer names the scenarios that prove it (`US1-2` here,
`021 US1-3` in another spec) or starts with `Not applicable:`. `dev/check-spec-tests.py` checks the references.

- [x] **Personal data**: Absences with an optional note, and calendar feeds (hash only). → US1-1, US2-5
- [x] **Who reads it**: Absences: the member, the guardian and the team's viewers and managers; a feed only its owner. → US1-1, US2-1, US2-3
- [x] **Minors**: A guardian enters a current minor child's absences; the feed holds those children's events, and both end with the guardianship. → US1-1, US2-1
- [x] **Retention and erasure**: A feed ends on revoke, replacement, archive or unlink; absences are deleted 12 months after their last day, and with the member. → US2-2, 021 US1-3
- [x] **Export**: Absences are part of the member export. → 001 US3-3
