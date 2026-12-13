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


def ws(dialect=None, caps=("fileTarget", "changedLines"), imports=True):
    a = {"capabilities": list(caps)}
    if dialect:
        a["ignoreMarkerDialect"] = dialect
    if imports:
        a["listImports"] = ["x"]
    return {"adapter": a}


class SessionTest(unittest.TestCase):
    def test_status_outside_the_seven_is_flagged(self):
        s = oracle.summarise(report("Killed", "Pending"))
        self.assertEqual(s["unknown"], ["Pending"])
        self.assertEqual(oracle.summarise(report("Killed"))["unknown"], [])

    def test_plan_per_adapter(self):
        self.assertEqual(oracle.session_plan(ws("pit"), "pit")["dialect"], "pit")
        self.assertEqual(oracle.session_plan(ws("stryker", ("fileTarget",)), "dotnet")["dialect"], "stryker")
        self.assertEqual(oracle.session_plan(ws(None), "dart")["dialect"], "mutation-ignore")
        self.assertEqual(oracle.session_plan(ws("stryker-js"), "strykerjs")["dialect"], "stryker-js")

    def test_plan_mismatch_and_unknown_adapter_are_errors(self):
        with self.assertRaises(oracle.PlanError):
            oracle.session_plan(ws("stryker-js"), "pit")
        with self.assertRaises(oracle.PlanError):
            oracle.session_plan(ws("pit"), "gradle")

    def test_reuse_needs_filetarget_and_listimports(self):
        self.assertTrue(oracle.session_plan(ws("pit"), "pit")["reuse"])
        self.assertFalse(oracle.session_plan(ws("pit", ("changedLines",)), "pit")["reuse"])
        self.assertFalse(oracle.session_plan(ws("pit", imports=False), "pit")["reuse"])

    def test_since_expects_the_changed_lines_warning_without_the_capability(self):
        self.assertFalse(oracle.session_plan(ws("pit"), "pit")["since_warns"])
        self.assertTrue(oracle.session_plan(ws("pit", ("fileTarget",)), "pit")["since_warns"])

    def test_marker_comment_per_dialect(self):
        m = oracle.marker_comment
        self.assertEqual(m("pit", "NEGATE_CONDITIONALS", "r"), "// mutation-ignore next-line NEGATE_CONDITIONALS : r")
        self.assertEqual(m("stryker", "Equality", "r"), "// Stryker disable once Equality : r")
        self.assertEqual(m("stryker", None, "r"), "// Stryker disable once all : r")
        self.assertEqual(m("stryker-js", None, "r"), "// Stryker disable next-line all: r")
        self.assertEqual(m("mutation-ignore", ">=\u2192>", "r"), "// mutation-ignore next-line >=\u2192> : r")
        self.assertEqual(m("mutation-ignore", None, "r"), "// mutation-ignore next-line : r")

    def test_insert_marker_keeps_indent_and_line_endings(self):
        with tempfile.TemporaryDirectory() as d:
            p = os.path.join(d, "A.java")
            with open(p, "wb") as f:
                f.write(b"a\r\n\tb\r\nc\r\n")
            oracle.insert_marker(p, 2, "// m")
            with open(p, "rb") as f:
                self.assertEqual(f.read(), b"a\r\n\t// m\r\n\tb\r\nc\r\n")
            with open(p, "wb") as f:
                f.write(b"a\n  b\n")
            oracle.insert_marker(p, 2, "// m")
            with open(p, "rb") as f:
                self.assertEqual(f.read(), b"a\n  // m\n  b\n")
            with self.assertRaises(oracle.PlanError):
                oracle.insert_marker(p, 9, "// m")

    def test_exit_codes_per_case(self):
        ok = oracle.exit_ok
        for case in ("full", "reuse", "edit", "ignore"):
            self.assertTrue(ok(case, 0) and ok(case, 2))
            self.assertFalse(ok(case, 1) or ok(case, 3) or ok(case, 4) or ok(case, 64) or ok(case, 130))
        self.assertTrue(ok("diff", 3) and ok("diff", 0))
        self.assertFalse(ok("diff", 1) or ok("diff", 64))
        self.assertTrue(ok("cancel", 130))
        self.assertFalse(ok("cancel", 0) or ok("cancel", 1))

    def test_reuse_check(self):
        self.assertEqual(oracle.reuse_problems("x\nReused 2 of 2 files\n"), [])
        self.assertTrue(oracle.reuse_problems("Reused 1 of 2 files"))
        self.assertTrue(oracle.reuse_problems("Reused 0 of 0 files"))
        self.assertTrue(oracle.reuse_problems("nothing"))
        self.assertEqual(oracle.reuse_problems("Reused 1 of 2 files", expect_all=False), [])

    def test_ignore_delta(self):
        before = {"files": {"a.js": {"mutants": [{"status": "Survived"}, {"status": "Killed"}, {"status": "Timeout"}]}}}
        after = {"files": {"a.js": {"mutants": [
            {"status": "Ignored", "statusReason": "(ignored by a.js:7)"}, {"status": "Killed"}, {"status": "Timeout"}]}}}
        self.assertEqual(oracle.ignore_problems(before, after, "a.js", 7), [])
        self.assertTrue(oracle.ignore_problems(before, after, "a.js", 8))  # reason names another line
        self.assertTrue(oracle.ignore_problems(before, after, "a.js", 7, expected_delta=2))
        self.assertTrue(oracle.ignore_problems(before, before, "a.js", 7))  # nothing ignored
        grown = {"files": {"a.js": {"mutants": after["files"]["a.js"]["mutants"] + [{"status": "Killed"}]}}}
        self.assertTrue(any("total" in x for x in oracle.ignore_problems(before, grown, "a.js", 7)))
        moved = {"files": {"a.js": {"mutants": [
            {"status": "Ignored", "statusReason": "(ignored by a.js:7)"}, {"status": "Survived"}, {"status": "Survived"}]}}}
        self.assertTrue(oracle.ignore_problems(before, moved, "a.js", 7))  # a Timeout became Survived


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
