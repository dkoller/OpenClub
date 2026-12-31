# Spec Kit

[GitHub Spec Kit](https://github.com/github/spec-kit) adds spec-driven development: a feature is written down as a
specification, then a plan, then tasks, before it is implemented. The owner added it on 2026-12-16 (version 1.5.1,
installed from the official repository with `specify init --here --integration claude`).

It does not replace anything in [AGENTS.md](../../AGENTS.md): GitHub Issues stay the task source of truth, and review, CI,
the 5,000-line limit and the merge rules apply to specs and code as before.

## Files

| Path | Purpose |
| --- | --- |
| `.specify/memory/constitution.md` | The project principles. It points to AGENTS.md, the ADRs, the API contract and the privacy documents instead of repeating them |
| `.specify/templates/` | Templates for spec, plan, tasks, checklist and constitution |
| `.specify/scripts/bash/` | Helpers the commands call, for example to create a feature folder and branch |
| `.specify/workflows/`, `.specify/integrations/`, `.specify/*.json` | Spec Kit's own settings and file lists; leave them to the `specify` tool |
| `.claude/skills/speckit-*` | The `/speckit-*` commands for Claude Code |
| `specs/<number>-<name>/` | One folder per feature: `spec.md`, `plan.md`, `tasks.md` |

CI treats `.specify/**` and `specs/**` like other agent instructions and docs: they do not start the app test suites.

## Using it

In Claude Code, in the repository:

1. `/speckit-specify` with the feature in plain words, and the issue it serves.
2. `/speckit-clarify` for the open questions, before planning.
3. `/speckit-plan`: it must name the OpenAPI version, the migrations, the four languages and the privacy changes the
   feature needs (constitution principles I–III).
4. `/speckit-tasks`, optionally `/speckit-analyze` and `/speckit-checklist`.
5. `/speckit-implement`, inside the controlled development loop: one reviewable pull request per slice.

**A new feature starts as a draft spec in its own pull request**, and the owner's approval of that pull request is the
feature's approval (it names the decision and, if the API changes, the new OpenAPI version). A draft is a spec with
`**Status**: Draft`: its scenarios end with `Test: GAP` and it has no `**Code**:` line yet, which the checkers accept
only for drafts; its requirements must already name their scenarios and its `checklists/privacy.md` must answer the five
questions, so privacy is decided before any code. Its hand-written `plan.md` from `/speckit-plan` is kept while it is a
draft. When the feature is built, the implementing pull request sets `**Status**: Implemented`, adds the `**Code**:`
line, replaces every GAP with its test, and regenerates `plan.md` from the code (`python3 dev/spec-plan.py`).

### With Event Storming

Event Storming is a workshop with club members; Spec Kit turns its result into work for an agent. The board's events and
commands become the user stories and acceptance scenarios for `/speckit-specify` (given these events, when this command,
then this event); its hot spots become the questions for `/speckit-clarify`; aggregates, policies and read models feed
the data model and contracts in `/speckit-plan`. Storm one process and specify one feature at a time.

## Specs of existing features and their tests

The features built before Spec Kit get a spec written afterwards (`**Status**: Implemented`), one per area of
[features.md](../features.md), in `specs/0NN-<area>/spec.md`. They describe what the code does today, not wishes.

Every numbered acceptance scenario ends with the tests that prove it, so the existing tests are its acceptance tests:

```markdown
1. **Given** an archived member, **When** an editor reactivates them, **Then** they are active again. Test: `apps/api/src/test/kotlin/org/openclub/api/members/MemberArchiveHttpTest.kt::reactivatesAnArchivedMember`
2. **Given** ..., **Then** .... Test: `dev/auth-e2e/club-b-members.spec.js::exact test title`, `apps/web/src/members.test.ts::exact test title`
3. **Given** ..., **Then** .... Test: GAP
```

`path::name` names a Kotlin test function, the exact title of a JavaScript/TypeScript test, or the exact `name:` of a
CI workflow step (for what only CI exercises, such as the deployment scripts). GAP marks a scenario that
no test covers yet; the owner decided on 2026-12-16 that these gaps get tests too. The *Spec test links* workflow
(`.github/workflows/spec-tests.yml`) runs [`dev/check-spec-tests.py`](../../dev/check-spec-tests.py) on every change: it
fails when a scenario has no `Test:`, or when a named file or test no longer exists, so a renamed or deleted test cannot
silently leave a spec unproven. Since every gap got its test (2026-12-16), CI runs it with `--no-gaps`: a new scenario needs a test before it merges.

Every requirement names the scenarios that show it, so a requirement cannot drift away from its tests:

```markdown
- **FR-002**: Archiving ends the member's sign-in and access atomically; archived members leave every list. → US1-4, US1-5
```

`US1-4` is the fourth numbered scenario of user story 1, `EC-2` the second edge case with a test. The same checker fails
when a requirement names no scenario or one that does not exist, and when a scenario is named by no requirement: every
tested behaviour is a stated rule, so a new scenario needs a requirement (an existing one or a new `FR-…` line).

Every one of the contract's operations must also work in at least one API test: the contract check every API test runs
records each operation that answered with a 2xx, and the *Build and test* workflow fails when one is missing
([`dev/check-operation-coverage.py`](../../dev/check-operation-coverage.py)).

Each spec folder also holds two files that close the loop to the code:

- **`plan.md`**, generated by [`dev/spec-plan.py`](../../dev/spec-plan.py) from the spec's `**Code**:` files: the HTTP
  operations (with the contract's operation ids), the database tables its SQL uses, the permissions it checks, and its
  server, web and test files. It is never edited by hand; CI fails when it is out of date, so a PR that adds a route,
  a table or a permission regenerates it (`python3 dev/spec-plan.py`) and the change shows in the review.
- **`checklists/privacy.md`**, the constitution's privacy principle for that area: personal data, who reads it,
  minors, retention and erasure, and export. Each answer names the scenarios that prove it (`US1-2`, or `021 US1-3` in
  another spec) or starts with `Not applicable:`; the link checker fails on a missing answer or reference.

The `reviewer` subagent (`.claude/agents/reviewer.md`) runs both checkers on every diff and reads the changed area's
requirements and scenarios beside it, the way `/speckit-analyze` compares artifacts: it reports behaviour no scenario
states, a contradicted requirement, and a scenario whose test would still pass if the behaviour broke, including a
numeric limit or window that the spec does not state or that a test checks on one side only, and a test that reaches
its result through another path (an earlier refusal, a trigger, raw SQL or injected values).

The nightly spec check reads each area with the read-only `spec-checker` subagent
(`.claude/agents/spec-checker.md`). It reports the kinds above for a whole area rather than a diff, plus a privacy
checklist answer that the code contradicts, and quotes the line next to every code reference, checked with `grep`
before it is reported. A strengthened test is shown to fail with `python3 dev/mutation-check.py` (one local
mutation, never committed; see [scaffold](scaffold.md)).

Each spec also names its code on a `**Code**:` line of backtick globs (`{a,b}` lists alternatives). On a pull
request the same workflow runs [`dev/check-spec-drift.py`](../../dev/check-spec-drift.py) over the changed files: it
**warns** (it does not fail) for every spec whose code changed while its `spec.md` did not, so a behaviour change cannot
slip past its spec unnoticed. A refactor or a fix that keeps the behaviour simply leaves the warning. It fails only when a
`**Code**:` line is missing or a glob matches no file, so the mapping follows renames.

## Updating

Install the new version from the official repository and refresh the files, then review the diff like any other change:

```sh
pip install "git+https://github.com/github/spec-kit.git@vX.Y.Z"
specify init --here --force --non-interactive --integration claude
```

Keep `.specify/memory/constitution.md`: the refresh must not overwrite it with the template.
