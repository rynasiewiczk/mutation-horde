"""python -m unittest tool/mutation/test_compare_runs.py  (from mobile/app)"""
import json
import os
import sys
import tempfile
import unittest

sys.path.insert(0, os.path.dirname(__file__))
import compare_runs  # noqa: E402


def report(statuses):
    return {"files": {"f.dart": {"mutants": [
        {"id": i, "status": s} for i, s in statuses.items()]}}}


class CompareRunsTest(unittest.TestCase):
    def run_pair(self, a, b):
        with tempfile.TemporaryDirectory() as d:
            pa, pb = os.path.join(d, "a.json"), os.path.join(d, "b.json")
            json.dump(report(a), open(pa, "w")); json.dump(report(b), open(pb, "w"))
            return compare_runs.main(pa, pb)

    def test_identical_runs_pass(self):
        self.assertEqual(self.run_pair({"m": "Killed"}, {"m": "Killed"}), 0)

    def test_killed_timeout_is_equivalent(self):
        self.assertEqual(self.run_pair({"m": "Timeout"}, {"m": "Killed"}), 0)
        self.assertEqual(compare_runs.classify({"m": "Killed"}, {"m": "Timeout"}),
                         ([], [("m", "Killed", "Timeout")]))

    def test_survived_timeout_flip_fails(self):
        self.assertEqual(self.run_pair({"m": "Survived"}, {"m": "Timeout"}), 1)

    def test_killed_survived_fails(self):
        self.assertEqual(self.run_pair({"m": "Killed"}, {"m": "Survived"}), 1)

    def test_missing_id_fails(self):
        self.assertEqual(self.run_pair({"m": "Killed", "n": "Killed"}, {"m": "Killed"}), 1)


if __name__ == "__main__":
    unittest.main()
