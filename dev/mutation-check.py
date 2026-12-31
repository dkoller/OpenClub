#!/usr/bin/env python3
"""Shows that a test fails when the behaviour it covers is removed: one local mutation of product code, never committed.

The nightly maintenance routine's spec check (its step 5, docs/concepts/ai/spec-kit.md) strengthens weak tests and
proves each by breaking the code once. Until 2026-12-31 every run wrote this by hand. This script first runs the tests
on the unchanged code, which must pass; then replaces OLD, which must occur exactly once in FILE, by NEW, runs the same
tests again and puts the file back byte for byte:

    python3 dev/mutation-check.py apps/api/src/main/kotlin/org/openclub/api/teams/Absences.kt \\
        't.today + 730' 't.today + 729' org.openclub.api.teams.AbsenceHttpTest
    python3 dev/mutation-check.py apps/web/src/schedule.ts "!== 'BACK'" "=== 'THERE'" src/schedule.test.ts

FILE is a .kt file, whose test classes run through dev/api-test.sh (a real PostgreSQL, no skipped tests), or a .ts/.tsx
file, whose test files run through apps/web's pinned vitest. FILE must have no uncommitted changes, so that
`git checkout -- FILE` is always a safe way back if the process is killed outright (SIGKILL); SIGTERM, SIGHUP and Ctrl-C
restore it (Gradle's daemon or vitest workers may still finish in the background). It prints one line and exits with:
    0  KILLED    the tests passed unchanged, ran on the mutation, and at least one failed
    1  SURVIVED  the tests ran on the mutation and all passed: the test does not cover it
    2  INVALID   bad arguments, the tests failed unchanged, or they did not run (compile error, no result, skipped or
                 no tests), or anything else went wrong
"""
import pathlib
import re
import signal
import subprocess
import sys

ROOT = pathlib.Path(__file__).resolve().parent.parent
COUNTS = re.compile(r'^(\S+): tests="(\d+)" skipped="(\d+)" failures="(\d+)" errors="(\d+)"$', re.M)


def run_kotlin(classes):
    """PASSED, FAILED or INVALID, and the detail."""
    out = subprocess.run([str(ROOT / "dev/api-test.sh"), *classes], cwd=ROOT, capture_output=True, text=True)
    text = out.stdout + out.stderr
    counts = {m[1]: tuple(map(int, m.groups()[1:])) for m in COUNTS.finditer(text)}
    if set(counts) != set(classes) or any(t == 0 or s > 0 for t, s, _, _ in counts.values()):
        return "INVALID", text  # api-test.sh deletes old results first, so a build that did not run leaves none
    failed = [name for name, (_, _, f, e) in counts.items() if f or e]
    return ("FAILED", "\n".join(failed)) if failed else ("PASSED", text)


def run_web(files):
    out = subprocess.run(["pnpm", "exec", "vitest", "run", *files], cwd=ROOT / "apps/web", capture_output=True, text=True)
    text = out.stdout + out.stderr
    summary = re.findall(r"^\s*Tests\s+(.*)$", text, re.M)
    # A file that did not load (syntax or import error) runs no test; a skipped test proves nothing.
    if not summary or "no tests" in summary[-1] or "skipped" in summary[-1] or "todo" in summary[-1]:
        return "INVALID", text
    return ("FAILED" if re.search(r"\d+ failed", summary[-1]) else "PASSED"), summary[-1]


def check(argv):
    if len(argv) < 4:
        print(__doc__.strip().split("\n\n")[1], file=sys.stderr)
        return "INVALID", "usage"
    name, old, new, tests = argv[0], argv[1], argv[2], argv[3:]
    path = ROOT / name
    web = path.suffix in (".ts", ".tsx")
    if not path.is_file() or path.suffix not in (".kt", ".ts", ".tsx"):
        return "INVALID", "FILE must be a .kt, .ts or .tsx file"
    if web != all(t.endswith((".ts", ".tsx")) for t in tests):
        return "INVALID", "give Kotlin test classes for Kotlin code, web test files for web code"
    tracked = subprocess.run(["git", "ls-files", "--error-unmatch", "--", name], cwd=ROOT, capture_output=True).returncode == 0
    if not tracked or subprocess.run(["git", "diff", "--quiet", "HEAD", "--", name], cwd=ROOT).returncode != 0:
        return "INVALID", f"{name} is untracked or has uncommitted changes; commit or stash them first"
    source = path.read_bytes()
    old_b, new_b = old.encode(), new.encode()
    if source.count(old_b) != 1 or old == new:
        return "INVALID", f"{old!r} occurs {source.count(old_b)} times in {name} (it must occur once, and differ from NEW)"
    run = run_web if web else run_kotlin
    before, detail = run(tests)
    if before != "PASSED":
        return "INVALID", "the tests do not pass on the unchanged code:\n" + detail
    print(f"mutating {name}; if this process is killed, run: git checkout -- {name}", file=sys.stderr)
    try:
        path.write_bytes(source.replace(old_b, new_b))
        after, detail = run(tests)
    finally:
        for sig in (signal.SIGTERM, signal.SIGHUP):
            signal.signal(sig, signal.SIG_IGN)  # a second signal must not interrupt the restore
        path.write_bytes(source)
    return {"FAILED": "KILLED", "PASSED": "SURVIVED"}.get(after, "INVALID"), detail


def main(argv):
    def stop(signum, _frame):
        raise SystemExit(f"stopped by signal {signum}")  # so check()'s finally restores the file
    for sig in (signal.SIGTERM, signal.SIGHUP):
        signal.signal(sig, stop)
    try:
        verdict, detail = check(argv)
    except (Exception, SystemExit, KeyboardInterrupt) as error:  # noqa: BLE001 - any failure is INVALID, never SURVIVED
        verdict, detail = "INVALID", f"{type(error).__name__}: {error}"
    print(f"{verdict} {' '.join(map(repr, argv[:3]))}")
    print(detail[-3000:], file=sys.stdout if verdict == "KILLED" else sys.stderr)
    return {"KILLED": 0, "SURVIVED": 1}.get(verdict, 2)


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
