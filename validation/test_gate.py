"""python -m unittest tool/mutation/validation/test_gate.py  (from mobile/app)"""
import json
import os
import sys
import tempfile
import unittest

sys.path.insert(0, os.path.dirname(__file__))
import gate_status  # noqa: E402
import oracle  # noqa: E402


def report(*statuses):
    return {"files": {"a.cs": {"mutants": [{"status": s} for s in statuses]}}}


class OracleTest(unittest.TestCase):
    def test_equal_reports_have_no_differences(self):
        r = report("Killed", "Survived", "Ignored")
        self.assertEqual(oracle.differences(r, r), [])

    def test_score_ignores_ignored_compile_and_runtime_errors(self):
        s = oracle.summarise(report("Killed", "Timeout", "Survived", "NoCoverage", "Ignored", "CompileError", "RuntimeError"))
        self.assertEqual(s["score"], 50.0)
        self.assertEqual(s["mutants"], 7)

    def test_no_scored_mutants_gives_no_score(self):
        self.assertIsNone(oracle.summarise(report("Ignored"))["score"])

    def test_count_status_and_score_differences_are_named(self):
        d = oracle.differences(report("Killed", "Killed"), report("Killed", "Survived", "Survived"))
        self.assertTrue(any(x.startswith("mutant count") for x in d))
        self.assertTrue(any(x.startswith("Detected") for x in d))
        self.assertTrue(any(x.startswith("Survived") for x in d))
        self.assertTrue(any(x.startswith("score") for x in d))

    def test_killed_versus_timeout_is_not_a_difference_but_detected_versus_survived_is(self):
        # Both are "detected": which of the two a mutant gets depends on the run's timeout setting.
        self.assertEqual([], oracle.differences(report("Killed", "Killed", "Survived"), report("Killed", "Timeout", "Survived")))
        d = oracle.differences(report("Killed", "Survived"), report("Timeout", "Timeout"))
        self.assertTrue(any(x.startswith("Survived") for x in d))
        self.assertTrue(any(x.startswith("score") for x in d))

    def test_standalone_files_outside_the_plugin_report_are_ignored(self):
        standalone = {"files": {"C:\w\src\A.cs": {"mutants": [{"status": "Killed"}]},
                                "C:\w\src\B.cs": {"mutants": [{"status": "Ignored"}] * 5}}}
        plugin = {"files": {"src/A.cs": {"mutants": [{"status": "Killed"}]}}}
        self.assertEqual(oracle.differences(standalone, plugin), [])

    def test_no_matching_file_is_a_difference(self):
        standalone = {"files": {"C:\w\src\B.cs": {"mutants": [{"status": "Killed"}]}}}
        plugin = {"files": {"src/A.cs": {"mutants": [{"status": "Killed"}]}}}
        self.assertTrue(any("no standalone file" in d for d in oracle.differences(standalone, plugin)))

    def test_a_malformed_report_is_an_error(self):
        with tempfile.TemporaryDirectory() as d:
            p = os.path.join(d, "r.json")
            with open(p, "w") as f:
                json.dump({"nofiles": 1}, f)
            with self.assertRaises(oracle.ReportError):
                oracle.load(p)
            self.assertEqual(oracle.main(["compare", "--standalone", p, "--plugin", p]), 2)

    def test_exit_codes(self):
        with tempfile.TemporaryDirectory() as d:
            a, b = os.path.join(d, "a.json"), os.path.join(d, "b.json")
            json.dump(report("Killed"), open(a, "w"))
            json.dump(report("Survived"), open(b, "w"))
            self.assertEqual(oracle.main(["compare", "--standalone", a, "--plugin", a]), 0)
            self.assertEqual(oracle.main(["compare", "--standalone", a, "--plugin", b]), 1)


HEAD = ("## Friction log\n\n| id | date | adapter | IDE/build | severity | description | status |\n"
        "|----|------|---------|-----------|----------|-------------|--------|\n")


def log(*rows):
    return HEAD + "".join(f"| {r} |\n" for r in rows) + "\n## Next\n"


class GateTest(unittest.TestCase):
    def test_empty_log_holds(self):
        self.assertEqual(gate_status.evaluate(gate_status.parse(log())), ([], []))

    def test_open_blocker_fails(self):
        f, _ = gate_status.evaluate(gate_status.parse(log("1 | d | pit | IU | Blocker | x | open")))
        self.assertEqual(len(f), 1)

    def test_fixed_blocker_passes(self):
        f, _ = gate_status.evaluate(gate_status.parse(log("1 | d | pit | IU | Blocker | x | fixed (abc1234)")))
        self.assertEqual(f, [])

    def test_major_needs_fix_or_deferral_with_workaround(self):
        row = "2 | d | pit | IU | Major | x | %s"
        for status, bad in [("open", True), ("deferred (later)", True), ("deferred (workaround in Known issues)", False), ("fixed (abc1234)", False)]:
            f, _ = gate_status.evaluate(gate_status.parse(log(row % status)))
            self.assertEqual(bool(f), bad, status)

    def test_open_minor_is_listed_not_failed(self):
        f, rest = gate_status.evaluate(gate_status.parse(log("3 | d | pit | IU | Minor | x | open")))
        self.assertEqual((f, len(rest)), ([], 1))

    def test_malformed_input_is_an_error(self):
        for text in ["nothing", "## Friction log\n", log("1 | d | pit | IU | Huge | x | open"), log("1 | d | pit")]:
            with self.assertRaises(gate_status.LogError):
                gate_status.parse(text)


if __name__ == "__main__":
    unittest.main()
