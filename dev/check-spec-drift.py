#!/usr/bin/env python3
"""Warn when a change touches a spec's code but not the spec.

Each specs/*/spec.md names its code on a `**Code**:` line of backtick globs; `{a,b}` lists alternatives.
Given the changed files (one per line on stdin, as from `git diff --name-only BASE...HEAD`), this prints a
GitHub warning for every spec whose code changed while its spec.md did not. It only warns: a refactor or a
fix that keeps the behaviour needs no spec change (docs/concepts/ai/spec-kit.md).
"""
import fnmatch
import pathlib
import re
import sys

ROOT = pathlib.Path(__file__).resolve().parent.parent


def expand(pattern):
    match = re.search(r"\{([^}]*)\}", pattern)
    if not match:
        return [pattern]
    head, tail = pattern[: match.start()], pattern[match.end():]
    return [p for alt in match.group(1).split(",") for p in expand(head + alt + tail)]


def code_globs():
    specs = {}
    for spec in sorted(ROOT.glob("specs/*/spec.md")):
        line = next((l for l in spec.read_text().splitlines() if l.startswith("**Code**:")), None)
        if line is None:
            if "**Status**: Draft" in spec.read_text():
                continue  # Not built yet: it names its code when it is implemented.
            print(f"::error file={spec.relative_to(ROOT)}::no **Code**: line")
            sys.exit(1)
        globs = [p for g in re.findall(r"`([^`]+)`", line) for p in expand(g)]
        for g in globs:
            if not any(ROOT.glob(g)):
                print(f"::error file={spec.relative_to(ROOT)}::code `{g}` matches no file")
                sys.exit(1)
        specs[str(spec.relative_to(ROOT))] = globs
    return specs


def main():
    changed = {l.strip() for l in sys.stdin if l.strip()}
    drift = 0
    for spec, globs in code_globs().items():
        hits = sorted(f for f in changed if any(fnmatch.fnmatchcase(f, g) for g in globs))
        if hits and spec not in changed:
            drift += 1
            shown = ", ".join(hits[:5]) + (" …" if len(hits) > 5 else "")
            print(f"::warning file={spec}::Code of this spec changed ({shown}) but the spec did not. "
                  "Update its scenarios if the behaviour changed.")
    print(f"{len(changed)} changed files, {drift} specs whose code changed without the spec")


if __name__ == "__main__":
    main()
