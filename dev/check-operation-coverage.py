#!/usr/bin/env python3
"""Fail when an operation of docs/contracts/openapi-v1.yaml never answered with a 2xx in the API tests.

    python3 dev/check-operation-coverage.py apps/api/build/contract-coverage.txt

The API tests' contract check (ContractCheck.kt) writes "METHOD /v1/template" for every operation that answered
with a 2xx; run this after the full `./gradlew test`. A denial-only test is not enough: every operation needs one
test where it works.
"""
import pathlib
import re
import sys

ROOT = pathlib.Path(__file__).resolve().parent.parent


def operations():
    found, path = [], None
    for line in (ROOT / "docs/contracts/openapi-v1.yaml").read_text().splitlines():
        if re.match(r"^  /v1/", line):
            path = line.strip().rstrip(":")
        elif path and re.match(r"^    (get|put|post|patch|delete):", line):
            found.append(f"{line.strip().rstrip(':').upper()} {path}")
        elif re.match(r"^\S", line):
            path = None
    return found


def main():
    report = pathlib.Path(sys.argv[1])
    if not report.exists():
        sys.exit(f"{report} is missing: run the full API test suite first")
    succeeded = set(report.read_text().split("\n"))
    missing = [op for op in operations() if op not in succeeded]
    for op in missing:
        print(f"::error::{op} never answered with a 2xx in the API tests")
    print(f"{len(operations())} operations, {len(missing)} without a successful test")
    sys.exit(1 if missing else 0)


if __name__ == "__main__":
    main()
