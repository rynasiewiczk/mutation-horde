"""Exit codes of measure.py: a crash, a missing scenario or a small workspace never reads as a below-20% result."""
import json
import os
import sys
import tempfile
import unittest
from unittest import mock

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import measure  # noqa: E402


def result(adapter, leaf_gain):
    scen = {s: {"reuseSeconds": 1.0, "gain": 0.9, "reusedFiles": 5, "files": 5} for s in measure.SCENARIOS}
    scen["leaf"]["gain"] = leaf_gain
    return {"adapter": adapter, "mutants": 300, "files": 5, "fullRunSeconds": 10.0, "historyBytes": 1, "scenarios": scen}


class ExitCodes(unittest.TestCase):
    def run_main(self, side_effect):
        with tempfile.TemporaryDirectory() as out, mock.patch.object(measure, "measure", side_effect=side_effect), \
                mock.patch.object(measure.os.path, "isfile", return_value=True):
            return measure.main(["--adapter", "pit-maven", "--out", out])

    def test_gain_at_threshold_passes(self):
        self.assertEqual(measure.EXIT_OK, self.run_main(lambda *a: result("pit-maven", 0.2)))

    def test_leaf_gain_below_threshold_is_its_own_code(self):
        self.assertEqual(measure.EXIT_BELOW, self.run_main(lambda *a: result("pit-maven", 0.19)))

    def test_failed_run_is_a_different_code(self):
        def boom(*a):
            raise measure.Failure("run exited 4")
        code = self.run_main(boom)
        self.assertEqual(measure.EXIT_FAIL, code)
        self.assertNotEqual(measure.EXIT_BELOW, code)

    def test_missing_launcher_fails(self):
        with mock.patch.object(measure, "LAUNCHER", os.path.join(tempfile.gettempdir(), "no-such-launcher")):
            self.assertEqual(measure.EXIT_FAIL, measure.main(["--adapter", "pit-maven"]))


class CrashCodes(unittest.TestCase):
    def test_corrupt_results_file_is_a_failure_not_below(self):
        with tempfile.TemporaryDirectory() as out,                 mock.patch.object(measure, "measure", side_effect=lambda *a: result("pit-maven", 0.1)),                 mock.patch.object(measure.os.path, "isfile", return_value=True):
            with open(os.path.join(out, "results.json"), "w") as f:
                f.write("{not json")
            self.assertEqual(measure.EXIT_FAIL, measure.main(["--adapter", "pit-maven", "--out", out]))

    def test_old_row_missing_a_scenario_is_a_failure(self):
        old = result("stryker-net", 0.5)
        del old["scenarios"]["hub"]
        with tempfile.TemporaryDirectory() as out,                 mock.patch.object(measure, "measure", side_effect=lambda *a: result("pit-maven", 0.5)),                 mock.patch.object(measure.os.path, "isfile", return_value=True):
            with open(os.path.join(out, "results.json"), "w") as f:
                json.dump([old], f)
            self.assertEqual(measure.EXIT_FAIL, measure.main(["--adapter", "pit-maven", "--out", out]))


class RunOnce(unittest.TestCase):
    def test_nonzero_exit_raises(self):
        done = mock.Mock(returncode=4, stdout="out", stderr="err")
        with mock.patch.object(measure.subprocess, "run", return_value=done):
            with self.assertRaises(measure.Failure):
                measure.run_once(".", "t", False, "r.json")

    def test_zero_exit_returns_output(self):
        done = mock.Mock(returncode=0, stdout="a", stderr="b")
        with mock.patch.object(measure.subprocess, "run", return_value=done):
            self.assertEqual("ab", measure.run_once(".", "t", True, "r.json")[1])


class Measure(unittest.TestCase):
    def run_with_mutants(self, count):
        with tempfile.TemporaryDirectory() as work,                 mock.patch.object(measure, "prepare"),                 mock.patch.object(measure, "run_once", return_value=(1.0, "Reused 1 of 1 files")),                 mock.patch.object(measure, "mutants_in", return_value=count),                 mock.patch.object(measure, "entry_bytes", return_value=0),                 mock.patch.object(measure, "reset"), mock.patch.object(measure, "edit"):
            return measure.measure("pit-maven", 1, work)

    def test_exactly_200_mutants_passes(self):
        self.assertEqual(200, self.run_with_mutants(200)["mutants"])

    def test_samples_are_kept(self):
        r = self.run_with_mutants(300)
        self.assertEqual(4, len(r["seedSamples"]))
        self.assertEqual(1, len(r["scenarios"]["leaf"]["samples"]))

    def test_workspace_below_200_mutants_fails(self):
        with tempfile.TemporaryDirectory() as work, \
                mock.patch.object(measure, "prepare"), \
                mock.patch.object(measure, "run_once", return_value=(1.0, "Reused 1 of 1 files")), \
                mock.patch.object(measure, "mutants_in", return_value=199), \
                mock.patch.object(measure, "entry_bytes", return_value=0), \
                mock.patch.object(measure, "reset"), mock.patch.object(measure, "edit"):
            with self.assertRaises(measure.Failure):
                measure.measure("pit-maven", 1, work)

    def test_run_without_reused_line_fails(self):
        with tempfile.TemporaryDirectory() as work, \
                mock.patch.object(measure, "prepare"), \
                mock.patch.object(measure, "run_once", return_value=(1.0, "no summary")), \
                mock.patch.object(measure, "mutants_in", return_value=500), \
                mock.patch.object(measure, "entry_bytes", return_value=0), \
                mock.patch.object(measure, "reset"), mock.patch.object(measure, "edit"):
            with self.assertRaises(measure.Failure):
                measure.measure("pit-maven", 1, work)

    def test_every_scenario_is_rendered(self):
        text = measure.render([result("pit-maven", 0.5)], 3)
        for s in measure.SCENARIOS:
            self.assertIn(f"| {s} |", text)

    def test_a_tiny_negative_gain_renders_as_zero(self):
        self.assertNotIn("-0%", measure.render([result("pit-maven", -0.0004)], 3))


class Generated(unittest.TestCase):
    def test_workspaces_are_deterministic_and_large_enough(self):
        for gen in (measure.generate_pit, measure.generate_dotnet):
            with tempfile.TemporaryDirectory() as a, tempfile.TemporaryDirectory() as b:
                info = gen(a)
                gen(b)
                self.assertEqual(self.tree(a), self.tree(b))
                sources = [k for k in self.tree(a) if k.replace("\\", "/").count("/K") and "Test" not in k]
                self.assertGreaterEqual(len(sources), measure.PACKAGES * measure.CLASSES)
                for key in ("leaf", "hub", "test"):
                    self.assertTrue(os.path.isfile(os.path.join(a, info[key])), info[key])

    @staticmethod
    def tree(root):
        out = {}
        for base, _d, files in os.walk(root):
            for f in files:
                p = os.path.join(base, f)
                with open(p, "rb") as h:
                    out[os.path.relpath(p, root)] = h.read()
        return out


if __name__ == "__main__":
    unittest.main()
