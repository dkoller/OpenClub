# Privacy checklist: Self sign-in and invitations

The constitution's privacy principle for this area. Each answer names the scenarios that prove it (`US1-2` here,
`021 US1-3` in another spec) or starts with `Not applicable:`. `dev/check-spec-tests.py` checks the references.

- [x] **Personal data**: Sign-in identities (issuer, subject), invitations (hash only), the invitation email address and, only while an invitation email waits to be sent, its text with the full link (decision 126). → US1-3, US2-1, US2-8
- [x] **Who reads it**: Only editors see invitations; a refused acceptance reveals nothing. → US1-5, US2-1
- [x] **Minors**: Only adults are invitable; a child is linked only through a guardian's invitation. → US2-2, US3-1, US3-2
- [x] **Retention and erasure**: Ended invitations and accounts without a member expire. → 021 US1-5
- [x] **Export**: The member's invitations and whether a sign-in is linked are part of the member export. → 001 US3-3
