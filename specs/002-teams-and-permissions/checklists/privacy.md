# Privacy checklist: Teams and permissions

The constitution's privacy principle for this area. Each answer names the scenarios that prove it (`US1-2` here,
`021 US1-3` in another spec) or starts with `Not applicable:`. `dev/check-spec-tests.py` checks the references.

- [x] **Personal data**: Team rosters, roles and permissions linked to members. → US1-1, US2-1, US3-1
- [x] **Who reads it**: Rosters need directory and team rights; team managers see contacts only of their teams' active members and those children's guardians; permission managers see the names of active members who hold a grant or the administrator role, with those grants and roles. → US1-6, US4-1, US4-2, US2-1, US3-1
- [x] **Minors**: A coach sees a child's own email and phone, if stored, and the guardians' contacts, only for active children of their team; each read made as team manager is logged (decision 124). → US4-2
- [x] **Retention and erasure**: Assignments and grants go with the member's erasure; permission changes stay in the audit trail for 12 months. → 001 US5-1, 021 US1-1
- [x] **Export**: Teams and permissions are part of the member export. → 001 US3-3
