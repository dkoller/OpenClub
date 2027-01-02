# Privacy checklist: Layout and languages

The constitution's privacy principle for this area. Each answer names the scenarios that prove it (`US1-2` here,
`021 US1-3` in another spec) or starts with `Not applicable:`. `dev/check-spec-tests.py` checks the references.

- [x] **Personal data**: Not applicable: the layout stores no personal data of its own; the language choice stays in the browser. Two stores in these files belong to other areas: the invitation code, kept in the tab's session storage until the invitation is accepted or the tab is closed (003 self sign-in), and the time of the last notification the service worker showed, kept in the browser's cache storage (013 notifications).
- [x] **Who reads it**: Menu entries show only to people who can use them. → US1-1
- [x] **Minors**: Not applicable: no personal data.
- [x] **Retention and erasure**: Not applicable: no personal data.
- [x] **Export**: Not applicable: no personal data.
