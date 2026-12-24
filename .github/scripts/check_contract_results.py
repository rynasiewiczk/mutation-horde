"""Checks one contract-test cell after `./gradlew adapterContractTest` (release spec 13-14).

    python3 .github/scripts/check_contract_results.py --executed N [--describe tool=version ...]

--executed: the number of adapter tests that must have run (not skipped) across core and ui. A cell whose tests are
silently not found, or deselected by mistake, fails here even when Gradle passed.
--describe: each tool must appear in a build/contract/describe.log (written by ContractGate.checkDescribe) and every
describe of it must report that version.
Exit 0 when both hold, 1 otherwise. Reads from the current directory (the repository root).
"""
import argparse
import glob
import sys
import xml.etree.ElementTree as ET


def counts(pattern="*/build/test-results/adapterContractTest/*.xml"):
    run, skipped, names = 0, 0, []
    for path in sorted(glob.glob(pattern)):
        for case in ET.parse(path).getroot().iter("testcase"):
            if case.find("skipped") is not None:
                skipped += 1
            else:
                run += 1
                names.append(f"{case.get('classname')} > {case.get('name')}")
    return run, skipped, names


def describes(pattern="*/build/contract/describe.log"):
    seen = {}
    for path in glob.glob(pattern):
        with open(path, encoding="utf-8") as f:
            for line in f:
                tool, _, version = line.strip().partition("=")
                if tool:
                    seen.setdefault(tool, set()).add(version)
    return seen


def main(argv=None):
    parser = argparse.ArgumentParser()
    parser.add_argument("--executed", type=int, required=True)
    parser.add_argument("--describe", action="append", default=[])
    args = parser.parse_args(argv)
    ok = True

    run, skipped, names = counts()
    print(f"adapter tests run: {run}, skipped: {skipped}")
    for name in names:
        print(f"  ran {name}")
    if run != args.executed:
        print(f"FAIL expected {args.executed} adapter tests to run, {run} ran")
        ok = False

    seen = describes()
    for pair in args.describe:
        tool, _, version = pair.partition("=")
        versions = seen.get(tool)
        if not versions:
            print(f"FAIL no describe of {tool} was checked")
            ok = False
        elif versions != {version}:
            print(f"FAIL describe of {tool} reported {sorted(versions)}, expected {version}")
            ok = False
        else:
            print(f"describe {tool}={version}")
    return 0 if ok else 1


if __name__ == "__main__":
    sys.exit(main())
