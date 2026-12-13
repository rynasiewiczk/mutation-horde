"""python -m unittest tool/mutation/validation/test_gate.py  (from mobile/app)"""
import json
import os
import shutil
import subprocess
import sys
import tempfile
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
BASH = shutil.which("bash")
sys.path.insert(0, HERE)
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

    def test_insert_above_line_one_keeps_a_bom_first_and_a_shebang_first(self):
        with tempfile.TemporaryDirectory() as d:
            p = os.path.join(d, "A.java")
            for before, after in [(b"\xef\xbb\xbfa\n", b"\xef\xbb\xbf// m\na\n"),
                                  (b"#!/usr/bin/env node\na\n", b"#!/usr/bin/env node\n// m\na\n")]:
                with open(p, "wb") as f:
                    f.write(before)
                oracle.insert_marker(p, 1, "// m")
                with open(p, "rb") as f:
                    self.assertEqual(f.read(), after)

    def test_append_comment_keeps_line_endings(self):
        with tempfile.TemporaryDirectory() as d:
            p = os.path.join(d, "A.cs")
            with open(p, "wb") as f:
                f.write(b"a\r\nb\r\n")
            oracle.append_comment(p, 2, "// c")
            with open(p, "rb") as f:
                self.assertEqual(f.read(), b"a\r\nb // c\r\n")
            with self.assertRaises(oracle.PlanError):
                oracle.append_comment(p, 3, "// c")

    def test_diff_run_mutants_must_sit_on_the_changed_line(self):
        def at(*lines):
            return {"files": {"a": {"mutants": [{"status": "Killed", "location": {"start": {"line": n}}} for n in lines]}}}
        block = {"files": {"a": {"mutants": [{"status": "Killed", "location": {"start": {"line": 3}, "end": {"line": 8}}}]}}}
        self.assertEqual(oracle.lines_problems(block, 5), [])  # a block removal covering the line
        self.assertTrue(oracle.lines_problems(block, 9))
        self.assertEqual(oracle.lines_problems(at(5, 5), 5), [])
        self.assertTrue(oracle.lines_problems(at(5, 6), 5))
        self.assertTrue(oracle.lines_problems(at(), 5))
        self.assertEqual(oracle.lines_problems(at(), 5, expect_any=False), [])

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

    def test_ignore_defaults_to_exactly_one_mutant(self):
        def ign(n):
            return {"files": {"src/a.js": {"mutants": [{"status": "Ignored", "statusReason": "r (ignored by a.js:7)"}] * n}}}
        before = {"files": {"src/a.js": {"mutants": [{"status": "Survived"}] * 2}}}
        self.assertEqual(oracle.ignore_problems(before, ign(2), "src/a.js", 7, expected_delta=2), [])
        self.assertTrue(oracle.ignore_problems(before, ign(2), "src/a.js", 7))  # an over-ignoring dialect bug

    def test_ignore_is_counted_by_the_mutants_naming_the_marker(self):
        before = {"files": {"a.js": {"mutants": [{"status": "Survived"}, {"status": "Ignored"}, {"status": "Timeout"}]}}}
        # the marker ignores one mutant and another changes status because of it: the Ignored total does not move
        after = {"files": {"a.js": {"mutants": [
            {"status": "Ignored", "statusReason": "(ignored by a.js:7)"}, {"status": "Killed"}, {"status": "Timeout"}]}}}
        self.assertEqual(oracle.ignore_problems(before, after, "a.js", 7), [])
        self.assertTrue(oracle.ignore_problems(before, after, "a.js", 8))  # reason names another line
        self.assertTrue(oracle.ignore_problems(before, after, "a.js", 17))  # not a substring match
        self.assertTrue(oracle.ignore_problems(before, after, "b.js", 7))  # another file
        self.assertTrue(oracle.ignore_problems(before, after, "a.js", 7, expected_delta=2))
        self.assertEqual(oracle.ignore_problems(before, after, "a.js", 7, expected_delta=1), [])
        self.assertTrue(oracle.ignore_problems(before, before, "a.js", 7))  # nothing ignored
        grown = {"files": {"a.js": {"mutants": after["files"]["a.js"]["mutants"] + [{"status": "Killed"}]}}}
        self.assertTrue(any("total" in x for x in oracle.ignore_problems(before, grown, "a.js", 7)))

class SessionCliTest(unittest.TestCase):
    def test_subcommand_exit_codes(self):
        with tempfile.TemporaryDirectory() as d:
            cfg = os.path.join(d, "c.json")
            with open(cfg, "w") as f:
                json.dump({"workspaces": [{"name": "w", **ws("pit")}]}, f)
            self.assertEqual(oracle.main(["plan", "--config", cfg, "--workspace", "w", "--adapter", "pit"]), 0)
            self.assertEqual(oracle.main(["plan", "--config", cfg, "--workspace", "w", "--adapter", "dart"]), 2)
            self.assertEqual(oracle.main(["plan", "--config", cfg, "--workspace", "x", "--adapter", "pit"]), 2)
            self.assertEqual(oracle.main(["exit-ok", "--case", "full", "--rc", "2"]), 0)
            self.assertEqual(oracle.main(["exit-ok", "--case", "full", "--rc", "1"]), 1)
            before, after = os.path.join(d, "b.json"), os.path.join(d, "a.json")
            with open(before, "w") as f:
                json.dump(report("Survived", "Killed"), f)
            with open(after, "w") as f:
                json.dump({"files": {"a.cs": {"mutants": [{"status": "Ignored", "statusReason": "x (ignored by a.cs:3)"}, {"status": "Killed"}]}}}, f)
            self.assertEqual(oracle.main(["ignore-check", "--before", before, "--after", after, "--file", "a.cs", "--line", "3"]), 0)
            self.assertEqual(oracle.main(["ignore-check", "--before", before, "--after", before, "--file", "a.cs", "--line", "3"]), 1)
            self.assertEqual(oracle.main(["ignore-check", "--before", before, "--after", os.path.join(d, "none"), "--file", "a.cs", "--line", "3"]), 2)
            log = os.path.join(d, "l.log")
            with open(log, "w") as f:
                f.write("Reused 2 of 2 files")
            self.assertEqual(oracle.main(["reuse-check", "--log", log]), 0)


HEAD = ("## Friction log\n\n| id | date | adapter | IDE/build | severity | description | status |\n"
        "|----|------|---------|-----------|----------|-------------|--------|\n")


def log(*rows):
    return HEAD + "".join(f"| {r} |\n" for r in rows) + "\n## Next\n"


@unittest.skipUnless(shutil.which("bash") and shutil.which("git"), "needs bash and git")
class CliSessionScriptTest(unittest.TestCase):
    """The control flow of cli_session.sh, against a stub launcher that writes a canned one-mutant report."""

    def setUp(self):
        self.d = tempfile.TemporaryDirectory()
        d = self.d.name
        self.repo = os.path.join(d, "repo")
        os.mkdir(self.repo)
        with open(os.path.join(self.repo, "a.js"), "w", newline="\n") as f:
            f.write("x\ny\n")
        with open(os.path.join(self.repo, ".mutation-controller.json"), "w") as f:
            json.dump({"workspaces": [{"name": "w", "adapter": {"ignoreMarkerDialect": "stryker-js", "capabilities": ["changedLines"]}}]}, f)
        self.stub = os.path.join(d, "stub.sh")
        with open(self.stub, "w", newline="\n") as f:
            f.write('#!/usr/bin/env bash\nwhile [[ $# -gt 0 ]]; do [[ "$1" == --report-out ]] && out="$2"; shift; done\n'
                    'echo \'{"files":{"a.js":{"mutants":[{"status":"Killed","location":{"start":{"line":1},"end":{"line":1}}}]}}}\' >"$out"\nexit 0\n')
        for cmd in (["init", "-q"], ["add", "-A"], ["-c", "user.name=t", "-c", "user.email=t@t", "commit", "-qm", "i"]):
            subprocess.run(["git", "-C", self.repo, *cmd], check=True)

    def tearDown(self):
        self.d.cleanup()

    def run_script(self, *extra, adapter="strykerjs"):
        args = [BASH, os.path.join(HERE, "cli_session.sh"), "--repo", self.repo, "--workspace", "w", "--adapter", adapter,
                "--target", "a.js", "--ignore-line", "1", "--launcher", self.stub, *extra]
        return subprocess.run(args, capture_output=True, text=True).returncode

    def test_usage_error_exits_2(self):
        self.assertEqual(subprocess.run([BASH, os.path.join(HERE, "cli_session.sh")], capture_output=True).returncode, 2)

    def test_adapter_mismatch_exits_2(self):
        self.assertEqual(self.run_script(adapter="pit"), 2)

    def test_dirty_workspace_exits_3_before_any_run(self):
        with open(os.path.join(self.repo, "a.js"), "a") as f:
            f.write("z\n")
        self.assertEqual(self.run_script(), 3)

    def test_a_failed_case_exits_1(self):
        # the stub never ignores a mutant, so the ignore case fails
        self.assertEqual(self.run_script(), 1)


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
