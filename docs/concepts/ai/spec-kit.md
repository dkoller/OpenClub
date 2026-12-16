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
| `.claude/skills/speckit-*` | The commands for Claude Code (added in the follow-up pull request, because together they exceed the 5,000-line limit) |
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

### With Event Storming

Event Storming is a workshop with club members; Spec Kit turns its result into work for an agent. The board's events and
commands become the user stories and acceptance scenarios for `/speckit-specify` (given these events, when this command,
then this event); its hot spots become the questions for `/speckit-clarify`; aggregates, policies and read models feed
the data model and contracts in `/speckit-plan`. Storm one process and specify one feature at a time.

## Updating

Install the new version from the official repository and refresh the files, then review the diff like any other change:

```sh
pip install "git+https://github.com/github/spec-kit.git@vX.Y.Z"
specify init --here --force --non-interactive --integration claude
```

Keep `.specify/memory/constitution.md`: the refresh must not overwrite it with the template.
