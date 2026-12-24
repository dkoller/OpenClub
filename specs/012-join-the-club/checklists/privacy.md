# Privacy checklist: Join the club

The constitution's privacy principle for this area. Each answer names the scenarios that prove it (`US1-2` here,
`021 US1-3` in another spec) or starts with `Not applicable:`. `dev/check-spec-tests.py` checks the references.

- [x] **Personal data**: Applications: name, birth date, email, phone, wished team, message; for a child also the parent's name and birth date, which become the parent's member record when no member has the address. → US1-2, US2-1, US2-2
- [x] **Who reads it**: Only editors; the public answer reveals nothing about existing members, and the open form shows only team names. → US1-2, US1-4, US2-1
- [x] **Minors**: A child applies only with a parent and is accepted only when that parent is known; the parent becomes the guardian. → US2-2, US2-3
- [x] **Retention and erasure**: An application is deleted when it is accepted or declined; one still open is deleted 60 days after it arrived, as the controller decided. → US2-1, 021 US1-3
- [x] **Export**: Not applicable: an application becomes member data only when accepted.
