# Privacy checklist: Planning tools

The constitution's privacy principle for this area. Each answer names the scenarios that prove it (`US1-2` here,
`021 US1-3` in another spec) or starts with `Not applicable:`. `dev/check-spec-tests.py` checks the references.

- [x] **Personal data**: Venue bookings (team and event title, no names) and coach messages. The message log keeps only the time, team, event, audience and count; the sender's name, subject and text are only in the queued emails (outbox), which follow the outbox retention. → US1-3, US3-1, US3-3
- [x] **Who reads it**: Members see bookings without names; message recipients never see addresses. → US1-3, US3-1
- [x] **Minors**: Guardians receive the message for a minor. → US3-1
- [x] **Retention and erasure**: Message texts follow the outbox retention. A log row stays with its event; once the event is deleted, the row loses it and goes a day after it was sent. → 013 EC-2, US3-3
- [x] **Export**: Not applicable: venues and the message log hold no member data.
