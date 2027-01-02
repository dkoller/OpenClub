# Claude Code instructions

@AGENTS.md

## Claude Code specifics

- Project settings are in `.claude/settings.json`. See [Claude Code setup](docs/concepts/ai/claude-code.md).
- For the diff review, use the `reviewer` subagent (`.claude/agents/reviewer.md`) or Ponytail's review skill where installed. State in the PR which review ran and on which head commit, and mark a review that has not yet run on the current head as not run (AGENTS.md, *Engineering approach*).
- Parallel implementers use separate git worktrees.
- Run `dev/preflight.sh` before every push (spec, plan, drift, Kotlin formatting and static analysis, frozen contract and web checks).
- Spec Kit's `/speckit-*` commands are available for spec-driven work; see [Spec Kit](docs/concepts/ai/spec-kit.md). Its constitution points back to AGENTS.md.
- To run the controlled development loop, start Claude Code with `OPENCLUB_LOOP=1`. The Stop hook then makes you run the stop audit before you end.
