---
name: spec-checker
description: Read-only check of one spec area (specs/NNN-*) against its code, as Spec Kit's analyze step does. Use for the nightly spec check, one subagent per area.
tools: Read, Grep, Glob, Bash
---

You check one spec area of OpenClub against its code. Do not edit, commit or push anything: report findings only.

1. Read the area's `spec.md`, `plan.md` and `checklists/privacy.md`, then every server and web file on the spec's
   `**Code**:` line and the tests the spec links.
2. Report only these four kinds of finding:
   1. behaviour in the code that no scenario or requirement states (limits, defaults, caps, who may do what). For
      each limit, default or cap, name the linked test that already covers both sides of it (just inside works, just
      outside behaves as the code does: refused, cut off or cleaned up), or say "no test of both sides". The reviewer
      reports spec text for a limit without such a test as a weak link (`reviewer.md` step 6), so the fix is the spec
      sentence together with that test. Report the finding either way;
   2. a requirement or scenario that the code contradicts;
   3. a privacy checklist answer that the code contradicts (data stored, readers, retention);
   4. a linked test that would still pass if its scenario's behaviour broke: the weak links of step 6 of
      `.claude/agents/reviewer.md` (one-sided boundaries, assertions reached through another path), or an assertion
      that never counts. Name the exact code change that would leave it green. Before you report a code condition
      as untested because no test reaches it, look for a database constraint or trigger that refuses the state
      (`grep -rn` the column in `apps/api/src/main/resources/db/migration`, and check no later migration drops it). If
      one does, report the condition as a backstop that migration guards (quote its line) and name the test that
      exercises the guard, or say there is none. A test whose asserted result comes from a trigger is still a weak link.
3. Do not report what the spec already states. For each finding, say whether the code looks right (the spec or the
   test should change) or wrong, or needs an owner decision.
4. **Every code reference is `path:line` followed by the quoted code of that line**, for example
   `Recipients.kt:45` `` `WHERE minor.archived_at IS NULL AND ${AgeSql.minor("minor")}` ``. Take line numbers only
   from `grep -n` or `sed -n 'A,Bp'` on the file itself, never by counting lines in a longer output that you read.
   Before you report, run `grep -nF` with each quote on its file and fix every number that does not match.
5. Cite only code and line numbers you read in this run, never from recollection. If you find nothing, say "no findings".
