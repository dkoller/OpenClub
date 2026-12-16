# Privacy checklist: Planning tools

The constitution's privacy principle for this area. Each answer names the scenarios that prove it (`US1-2` here,
`021 US1-3` in another spec) or starts with `Not applicable:`. `dev/check-spec-tests.py` checks the references.

- [x] **Personal data**: Venue bookings and coach messages (sender, audience, count). → US1-3, US3-1
- [x] **Who reads it**: Members see bookings without names; message recipients never see addresses. → US1-3, US3-1
- [x] **Minors**: Guardians receive the message for a minor. → US3-1
- [x] **Retention and erasure**: Message texts follow the outbox retention. → 013 EC-2
- [x] **Export**: Not applicable: venues and logs hold no member data beyond the sender.
