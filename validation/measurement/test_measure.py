"""Exit codes of measure.py: a crash, a missing scenario or a small workspace never reads as a below-20% result."""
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


class Measure(unittest.TestCase):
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


class Generated(unittest.TestCase):
    def test_workspaces_are_deterministic_and_large_enough(self):
        for gen in (measure.generate_pit, measure.generate_dotnet):
            with tempfile.TemporaryDirectory() as a, tempfile.TemporaryDirectory() as b:
                info = gen(a)
                gen(b)
                self.assertEqual(self.tree(a), self.tree(b))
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
