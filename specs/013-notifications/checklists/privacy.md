# Privacy checklist: Email and push notifications

The constitution's privacy principle for this area. Each answer names the scenarios that prove it (`US1-2` here,
`021 US1-3` in another spec) or starts with `Not applicable:`. `dev/check-spec-tests.py` checks the references.

- [x] **Personal data**: Notification switches, push devices and outbox messages. → US1-6, US2-1, EC-2
- [x] **Who reads it**: Members change only their own switches; editors see undelivered email subjects only. → US1-6, US3-1
- [x] **Minors**: Guardians are notified for their children. → US1-1, US1-4
- [x] **Retention and erasure**: Sent text 7 days, unsent 2 days, undelivered subjects 30 days. → EC-2, US3-1
- [x] **Export**: Switches and push devices (service host and dates, never the endpoint) are part of the member export (decision 117). → 001 US3-3
