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
    python3 dev/check-spec-tests.py --no-gaps  also fail on any GAP
"""
import glob
import os
import re
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SCENARIO = re.compile(r"^\s*\d+\.\s+\*\*Given\*\*")
TEST = re.compile(r"Test:\s*(.+)$")
REF = re.compile(r"`([^`]+?)::([^`]+)`")


def name_in(path, name):
    with open(os.path.join(ROOT, path), encoding="utf-8") as handle:
        source = handle.read()
    if path.endswith(".kt"):
        return re.search(r"fun\s+`?" + re.escape(name) + r"`?\s*\(", source) is not None
    if path.startswith(".github/workflows/"):
        return re.search(r"^\s*-?\s*name:\s*" + re.escape(name) + r"\s*$", source, re.MULTILINE) is not None
    return any(f"{quote}{name}{quote}" in source for quote in ("'", '"', "`"))


def main():
    no_gaps = "--no-gaps" in sys.argv[1:]
    errors, gaps, links = [], [], 0
    specs = sorted(glob.glob(os.path.join(ROOT, "specs", "*", "spec.md")))
    for spec in specs:
        relative = os.path.relpath(spec, ROOT)
        with open(spec, encoding="utf-8") as handle:
            for number, line in enumerate(handle, 1):
                where = f"{relative}:{number}"
                found = TEST.search(line)
                if not found:
                    if SCENARIO.match(line):
                        errors.append(f"{where}: scenario without 'Test:'")
                    continue
                target = found.group(1).strip()
                if target == "GAP":
                    gaps.append(where)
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
    for error in errors:
        print(f"error: {error}", file=sys.stderr)
    for gap in gaps:
        print(f"gap: {gap}", file=sys.stderr if no_gaps else sys.stdout)
    print(f"{len(specs)} specs, {links} test links, {len(gaps)} gaps, {len(errors)} errors")
    sys.exit(1 if errors or (no_gaps and gaps) else 0)


if __name__ == "__main__":
    main()
