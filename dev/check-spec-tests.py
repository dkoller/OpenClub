#!/usr/bin/env python3
"""Checks that every acceptance scenario in specs/*/spec.md names tests that exist (docs/concepts/ai/spec-kit.md).

Each numbered acceptance scenario ("1. **Given** ...") must end with a test link, and every other line with "Test:"
(edge cases) is checked the same way:

    ... **Then** the member is archived. Test: `apps/api/src/test/kotlin/org/openclub/api/members/MemberArchiveTest.kt::archivesAMember`
    ... Test: `dev/auth-e2e/club-b-members.spec.js::archive and undo`, `apps/web/src/members.test.ts::maps 409`
    ... Test: GAP

`path::name` is a test file and the test's name: a Kotlin `fun name(` or `` fun `name`( ``, the exact title of a
JavaScript/TypeScript `test(...)` / `it(...)`, or the exact `name:` of a step in a CI workflow under .github/workflows/
(for what only CI exercises, such as deployment scripts). GAP marks a scenario without a test yet.

    python3 dev/check-spec-tests.py            fail on a missing link, file or test; list GAPs
    python3 dev/check-spec-tests.py --no-gaps  also fail on any GAP, except in a spec whose status is Draft

Every requirement line ("- **FR-001**: ...") ends with the scenarios that show it, "→ US1-2, US2-1, EC-3": scenario 2
of user story 1, and so on; EC-n is the n-th edge case with a test. A reference to a scenario that does not exist, or a
requirement without references, fails, and so does a scenario that no requirement names. Each spec's
checklists/privacy.md must answer the five privacy questions with existing scenarios or "Not applicable:".
"""
import glob
import os
import re
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SCENARIO = re.compile(r"^\s*\d+\.\s+\*\*Given\*\*")
TEST = re.compile(r"Test:\s*(.+)$")
REF = re.compile(r"`([^`]+?)::([^`]+)`")
STORY = re.compile(r"^### User Story (\d+)")
NUMBERED = re.compile(r"^\s*(\d+)\.\s")
REQUIREMENT = re.compile(r"^- \*\*(FR-\d+)\*\*")
SCENARIO_ID = re.compile(r"^(US\d+-\d+|EC-\d+)$")


def name_in(path, name):
    with open(os.path.join(ROOT, path), encoding="utf-8") as handle:
        source = handle.read()
    if path.endswith(".kt"):
        return re.search(r"fun\s+`?" + re.escape(name) + r"`?\s*\(", source) is not None
    if path.startswith(".github/workflows/"):
        return re.search(r"^\s*-?\s*name:\s*" + re.escape(name) + r"\s*$", source, re.MULTILINE) is not None
    return any(f"{quote}{name}{quote}" in source for quote in ("'", '"', "`"))


PRIVACY = ("Personal data", "Who reads it", "Minors", "Retention and erasure", "Export")


def privacy_checklists(specs, known):
    """Every spec has checklists/privacy.md answering the five questions, each with scenarios ("US1-2" in this spec,
    "021 US1-3" in another) that exist, or "Not applicable:" and a reason."""
    errors = []
    for spec in specs:
        number = os.path.basename(os.path.dirname(spec))[:3]
        path = os.path.join(os.path.dirname(spec), "checklists", "privacy.md")
        relative = os.path.relpath(path, ROOT)
        if not os.path.exists(path):
            errors.append(f"{relative}: missing privacy checklist")
            continue
        text = open(path, encoding="utf-8").read()
        for label in PRIVACY:
            line = next((l for l in text.splitlines() if l.startswith(f"- [x] **{label}**: ")), None)
            if line is None:
                errors.append(f"{relative}: no checked answer for '{label}'")
                continue
            answer = line.split("**: ", 1)[1]
            if answer.startswith("Not applicable:") and len(answer) > len("Not applicable: ") + 5:
                continue
            refs = [r.strip() for r in answer.split("→", 1)[1].split(",")] if "→" in answer else []
            if not refs:
                errors.append(f"{relative}: '{label}' names no scenario and is not marked Not applicable")
            for ref in refs:
                parts = ref.split()
                other, name = (parts[0], parts[1]) if len(parts) == 2 else (number, ref)
                if name not in known.get(other, set()):
                    errors.append(f"{relative}: '{label}' names {ref}, which does not exist")
    return errors


def main():
    no_gaps = "--no-gaps" in sys.argv[1:]
    errors, gaps, drafted, links, requirements, unshown, known = [], [], [], 0, 0, 0, {}
    specs = sorted(glob.glob(os.path.join(ROOT, "specs", "*", "spec.md")))
    for spec in specs:
        relative = os.path.relpath(spec, ROOT)
        scenarios, references, story, section, edge = set(), [], 0, None, 0
        # A draft spec (a feature not built yet, awaiting the owner's approval) may still have GAPs.
        draft = "**Status**: Draft" in open(spec, encoding="utf-8").read()
        with open(spec, encoding="utf-8") as handle:
            for number, line in enumerate(handle, 1):
                where = f"{relative}:{number}"
                heading = STORY.match(line)
                if heading:
                    story, section = int(heading.group(1)), "story"
                elif line.startswith("### Edge Cases"):
                    section = "edge"
                elif line.startswith("## "):
                    section = None
                requirement = REQUIREMENT.match(line)
                if requirement:
                    requirements += 1
                    named = line.split("→", 1)[1].split(",") if "→" in line else []
                    named = [n.strip() for n in named if n.strip()]
                    if not named or not all(SCENARIO_ID.match(n) for n in named):
                        errors.append(f"{where}: {requirement.group(1)} needs '→ US1-2, EC-1' naming its scenarios")
                    references += [(where, n) for n in named]
                found = TEST.search(line)
                if found and section == "story" and NUMBERED.match(line):
                    scenarios.add(f"US{story}-{NUMBERED.match(line).group(1)}")
                elif found and section == "edge":
                    edge += 1
                    scenarios.add(f"EC-{edge}")
                if not found:
                    if SCENARIO.match(line):
                        errors.append(f"{where}: scenario without 'Test:'")
                    continue
                target = found.group(1).strip()
                if target == "GAP":
                    (drafted if draft else gaps).append(where)
                    continue
                refs = REF.findall(target)
                if not refs:
                    errors.append(f"{where}: 'Test:' needs `path::name` or GAP")
                for path, name in refs:
                    links += 1
                    if not os.path.isfile(os.path.join(ROOT, path)):
                        errors.append(f"{where}: {path} does not exist")
                    elif not name_in(path, name.strip()):
                        errors.append(f"{where}: no test '{name.strip()}' in {path}")
        for where, name in references:
            if name not in scenarios:
                errors.append(f"{where}: no scenario {name}")
        for name in sorted(scenarios - {name for _, name in references}):
            errors.append(f"{relative}: scenario {name} is named by no requirement")
            unshown += 1
        known[os.path.basename(os.path.dirname(spec))[:3]] = scenarios
    errors += privacy_checklists(specs, known)
    for error in errors:
        print(f"error: {error}", file=sys.stderr)
    for gap in gaps:
        print(f"gap: {gap}", file=sys.stderr if no_gaps else sys.stdout)
    for gap in drafted:
        print(f"planned: {gap}")
    print(f"{len(specs)} specs, {links} test links, {len(gaps)} gaps, {len(drafted)} planned in drafts, {requirements} requirements, "
          f"{unshown} scenarios no requirement names, {len(errors)} errors")
    sys.exit(1 if errors or (no_gaps and gaps) else 0)


if __name__ == "__main__":
    main()
