# Claude Code setup

Claude Code reads `CLAUDE.md`, not `AGENTS.md`. The root `CLAUDE.md` and the ones in `apps/web` and `apps/api` import the `AGENTS.md` next to them, so all agent tools follow the same rules. Put rules in `AGENTS.md`; put only Claude Code specifics in `CLAUDE.md`.

## Files

| File | Purpose |
| --- | --- |
| `CLAUDE.md` | Imports `AGENTS.md` and adds Claude Code specifics |
| `apps/web/CLAUDE.md`, `apps/api/CLAUDE.md` | Import the app's `AGENTS.md` |
| `.claude/settings.json` | Shared permissions and the Stop hook |
| `.claude/hooks/stop-audit.sh` | Stop hook for the controlled development loop |
| `.claude/agents/reviewer.md` | Subagent for the diff review, including the spec checks ([Spec Kit](spec-kit.md)); it reports findings and does not edit |
| `.claude/agents/spec-checker.md` | Read-only subagent that checks one spec area against its code for the nightly spec check, quoting every line it cites ([Spec Kit](spec-kit.md)) |
| `.claude/skills/speckit-*` | Spec Kit's commands ([Spec Kit](spec-kit.md)) |

Personal settings go in `.claude/settings.local.json`, which git ignores.

## Permissions

The shared settings allow the commands the loop needs without asking: Gradle, pnpm, everyday git commands, pushing a new branch, and `gh` for issues, pull requests and CI runs. They deny reading `.env` files, force pushes, `gh pr merge --admin`, `gh secret` and starting workflows by hand (this includes deployments). Claude Code matches command prefixes, so these rules are a convenience, not a security boundary: branch protection and the required CI checks remain the real gates.

## Running the controlled development loop

1. Start Claude Code in the repository root with the loop switched on:

   ```sh
   OPENCLUB_LOOP=1 claude
   ```

2. Ask it to run the controlled development loop from `AGENTS.md`.

With `OPENCLUB_LOOP=1`, the Stop hook blocks the first attempt to end and asks for the stop audit from `AGENTS.md`. After the audit, Claude Code may end. Without the variable, the hook does nothing, so ordinary sessions are not affected.

The hook cannot keep a session running after its execution limit, and it does not restart one. The next execution recovers from GitHub, as `AGENTS.md` describes.
