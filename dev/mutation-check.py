#!/usr/bin/env python3
"""Shows that a test fails when the behaviour it covers is removed: one local mutation of product code, never committed.

The nightly spec check strengthens weak tests and proves each by breaking the code once (AGENTS.md, routine step 5).
Until 2026-12-31 every run wrote this by hand, and a broken build could pass for a caught mutation. This script replaces
OLD, which must occur exactly once in FILE, by NEW, runs the given tests, and always puts the file back:

    python3 dev/mutation-check.py apps/api/src/main/kotlin/org/openclub/api/teams/Absences.kt \\
        't.today + 730' 't.today + 729' org.openclub.api.teams.AbsenceHttpTest
    python3 dev/mutation-check.py apps/web/src/schedule.ts "!== 'BACK'" "=== 'THERE'" src/schedule.test.ts

Kotlin test classes run through dev/api-test.sh (a real PostgreSQL, no skipped tests); web test files through vitest in
apps/web. It prints one line and exits with:
    0  KILLED    the tests ran and at least one failed
    1  SURVIVED  the tests ran and all passed: the test does not cover the mutation
    2  INVALID   the tests did not run (compile error, no result, skipped tests, no tests found) or bad arguments
"""
import pathlib
import re
import subprocess
import sys

ROOT = pathlib.Path(__file__).resolve().parent.parent
COUNTS = re.compile(r'^(\S+): tests="(\d+)" skipped="(\d+)" failures="(\d+)" errors="(\d+)"$', re.M)


def run_kotlin(classes):
    out = subprocess.run([str(ROOT / "dev/api-test.sh"), *classes], cwd=ROOT, capture_output=True, text=True)
    text = out.stdout + out.stderr
    counts = {m[1]: tuple(map(int, m.groups()[1:])) for m in COUNTS.finditer(text)}
    if set(counts) != set(classes) or any(t == 0 or s > 0 for t, s, _, _ in counts.values()):
        return "INVALID", text
    failed = [name for name, (_, _, f, e) in counts.items() if f or e]
    # A failing test always leaves a result; an error before any test ran leaves none, so it is caught above.
    return ("KILLED" if failed else "SURVIVED"), "\n".join(failed) if failed else text


def run_web(files):
    out = subprocess.run(["npx", "vitest", "run", *files], cwd=ROOT / "apps/web", capture_output=True, text=True)
    text = out.stdout + out.stderr
    tests = re.search(r"Tests\s+(.*)", text)
    if not tests or "no tests" in tests[1]:
        return "INVALID", text  # a file that did not load (syntax or import error) runs no test
    return ("KILLED" if re.search(r"\d+ failed", tests[1]) else "SURVIVED"), tests[0]


def main(argv):
    if len(argv) < 4:
        print(__doc__.strip().split("\n\n")[1], file=sys.stderr)
        return 2
    path, old, new, tests = ROOT / argv[0], argv[1], argv[2], argv[3:]
    web = path.suffix in (".ts", ".tsx")
    if web != all(t.endswith((".ts", ".tsx")) for t in tests) or not path.is_file():
        print("INVALID: give Kotlin test classes for Kotlin code, web test files for web code", file=sys.stderr)
        return 2
    source = path.read_text()
    if source.count(old) != 1 or old == new:
        print(f"INVALID: {old!r} occurs {source.count(old)} times in {argv[0]} (it must occur once, and differ from NEW)", file=sys.stderr)
        return 2
    path.write_text(source.replace(old, new))
    try:
        verdict, detail = (run_web if web else run_kotlin)(tests)
    finally:
        path.write_text(source)
    print(f"{verdict} {argv[0]}: {old!r} -> {new!r}")
    if verdict != "KILLED":
        print(detail[-3000:], file=sys.stderr)
    else:
        print(detail)
    return {"KILLED": 0, "SURVIVED": 1}.get(verdict, 2)


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
