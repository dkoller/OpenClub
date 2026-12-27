# Privacy checklist: Data lifecycle and retention

The constitution's privacy principle for this area. Each answer names the scenarios that prove it (`US1-2` here,
`021 US1-3` in another spec) or starts with `Not applicable:`. `dev/check-spec-tests.py` checks the references.

- [x] **Personal data**: Every record with a retention period. → US1-3
- [x] **Who reads it**: The cleanup job runs without a reader. → US1-1
- [x] **Minors**: Guardian links and minors follow the same periods. → US1-3
- [x] **Retention and erasure**: Periods per controller decision C10 and decision 111, and for the other records per the table in [retention-cleanup.md](../../../docs/security/retention-cleanup.md) (FR-001); bounded batches. → US1-1, US1-2, US1-3, US1-4, US1-5, US1-6
- [x] **Export**: Not applicable: deletion, not export.
