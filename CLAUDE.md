# Claude Code instructions

@AGENTS.md

## Claude Code specifics

- Project settings are in `.claude/settings.json`. See [Claude Code setup](docs/concepts/ai/claude-code.md).
- For the diff review, use the `reviewer` subagent (`.claude/agents/reviewer.md`) or Ponytail's review skill where installed. State in the PR which review ran.
- Parallel implementers use separate git worktrees.
- To run the controlled development loop, start Claude Code with `OPENCLUB_LOOP=1`. The Stop hook then makes you run the stop audit before you end.
