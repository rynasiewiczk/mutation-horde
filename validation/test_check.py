"""python -m unittest tool/mutation/validation/test_check.py  (from mobile/app)"""
import json
import os
import sys
import tempfile
import unittest

sys.path.insert(0, os.path.dirname(__file__))
import check  # noqa: E402


def scenario(**kw):
    base = {"id": "kill", "workspace": "shop", "target": "lib/pricing.dart"}
    base.update(kw)
    return base


def manifest(*scenarios, adapter="dart_mutant"):
    return {"adapter": adapter, "scenarios": list(scenarios)}


class ManifestLoaderTest(unittest.TestCase):
    def load(self, doc):
        with tempfile.TemporaryDirectory() as d:
            p = os.path.join(d, "scenarios.json")
            with open(p, "w") as f:
                json.dump(doc, f)
            return check.load_manifest(p)

    def test_valid_manifest_loads(self):
        m = self.load(manifest(scenario(), scenario(id="b")))
        self.assertEqual([s["id"] for s in m.scenarios], ["kill", "b"])
        self.assertEqual(m.adapter, "dart_mutant")

    def test_missing_required_field_is_error(self):
        for field in ("id", "workspace", "target"):
            s = scenario()
            del s[field]
            with self.assertRaises(check.ManifestError, msg=field):
                self.load(manifest(s))

    def test_duplicate_id_is_error(self):
        with self.assertRaises(check.ManifestError):
            self.load(manifest(scenario(), scenario()))

    def test_unknown_adapter_is_error(self):
        with self.assertRaises(check.ManifestError):
            self.load(manifest(scenario(), adapter="nope"))

    def test_unknown_toggle_is_error(self):
        with self.assertRaises(check.ManifestError):
            self.load(manifest(scenario(toggles=["flakey"])))

    def test_known_toggles_load(self):
        m = self.load(manifest(scenario(toggles=["broken", "flaky"])))
        self.assertEqual(m.scenarios[0]["toggles"], ["broken", "flaky"])

    def test_select_unknown_scenario_is_error(self):
        m = self.load(manifest(scenario()))
        with self.assertRaises(check.ManifestError):
            m.select("ghost")

    def test_disabled_listed_but_not_selected(self):
        m = self.load(manifest(scenario(), scenario(id="off", enabled=False)))
        self.assertEqual([s["id"] for s in m.scenarios], ["kill", "off"])
        self.assertEqual([s["id"] for s in m.select(None)], ["kill"])

    def test_select_by_id_returns_that_scenario(self):
        m = self.load(manifest(scenario(), scenario(id="b")))
        self.assertEqual([s["id"] for s in m.select("b")], ["b"])

    def test_steps_order_is_preserved(self):
        steps = [{"patch": "c.patch"}, {"run": True}, {"patch": "a.patch"}, {"run": True}]
        m = self.load(manifest(scenario(steps=steps)))
        self.assertEqual(m.scenarios[0]["steps"], steps)

    def test_top_level_overlay_key_is_error(self):
        with self.assertRaises(check.ManifestError):
            self.load(manifest(scenario(overlay={"baselineRuns": 2})))
        with self.assertRaises(check.ManifestError):
            self.load(manifest(scenario(overlay={"timeouts": {"run": 5}})))

    def test_overlay_under_workspaces_loads(self):
        ov = {"workspaces": [{"name": "shop", "baselineRuns": 2}]}
        m = self.load(manifest(scenario(overlay=ov)))
        self.assertEqual(m.scenarios[0]["overlay"], ov)

    def test_overlay_workspace_without_name_is_error(self):
        with self.assertRaises(check.ManifestError):
            self.load(manifest(scenario(overlay={"workspaces": [{"baselineRuns": 2}]})))

    def test_unreadable_manifest_is_error(self):
        with self.assertRaises(check.ManifestError):
            check.load_manifest("/no/such/scenarios.json")



def rep(files, test_files=None):
    """files: {path: [status | (status, [killer ids])]}"""
    out = {"files": {}}
    for path, muts in files.items():
        ms = []
        for i, m in enumerate(muts):
            status, killers = (m, None) if isinstance(m, str) else m
            d = {"id": f"{path}:{i}", "status": status}
            if killers:
                d["killedBy"] = killers
            ms.append(d)
        out["files"][path] = {"mutants": ms}
    if test_files:
        out["testFiles"] = {p: {"tests": [{"id": i, "name": i} for i in ids]}
                            for p, ids in test_files.items()}
    return out


def exp(files=None, **kw):
    d = {"exit": 0, "report": "present", "files": files if files is not None else {}}
    d.update(kw)
    return d


class CompareTest(unittest.TestCase):
    def run_compare(self, report, expected, code=0, stderr="", stdout=""):
        with tempfile.TemporaryDirectory() as d:
            rp = None
            if report is not None:
                rp = os.path.join(d, "r.json")
                with open(rp, "w") as f:
                    f.write(report if isinstance(report, str) else json.dumps(report))
            ep = os.path.join(d, "e.json")
            with open(ep, "w") as f:
                json.dump(expected, f)
            sp = os.path.join(d, "stderr.txt")
            with open(sp, "w") as f:
                f.write(stderr)
            op = os.path.join(d, "stdout.txt")
            with open(op, "w") as f:
                f.write(stdout)
            return check.compare(rp, ep, code, sp, op)

    def test_status_mapping(self):
        r = rep({"a.dart": ["Killed", "Timeout", "Survived", "NoCoverage",
                            "CompileError", "RuntimeError", "Ignored"]})
        e = exp({"a.dart": {"detected": 2, "Survived": 1, "NoCoverage": 1,
                            "CompileError": 1, "RuntimeError": 1, "Ignored": 1}})
        self.assertEqual(self.run_compare(r, e).code, 0)

    def test_killed_timeout_swap_passes(self):
        r = rep({"a.dart": ["Timeout"]})
        self.assertEqual(self.run_compare(r, exp({"a.dart": {"detected": 1}})).code, 0)

    def test_survived_killed_swap_fails_naming_file_and_class(self):
        res = self.run_compare(rep({"a.dart": ["Killed"]}), exp({"a.dart": {"Survived": 1}}))
        self.assertEqual(res.code, 1)
        text = "\n".join(res.failures)
        self.assertIn("a.dart", text)
        self.assertIn("Survived", text)

    def test_compile_runtime_swap_fails(self):
        r = rep({"a.dart": ["RuntimeError"]})
        self.assertEqual(self.run_compare(r, exp({"a.dart": {"CompileError": 1}})).code, 1)

    def test_unexpected_runtime_error_fails(self):
        r = rep({"a.dart": ["Killed", "RuntimeError"]})
        self.assertEqual(self.run_compare(r, exp({"a.dart": {"detected": 1}})).code, 1)

    def test_file_on_one_side_only_fails(self):
        r = rep({"a.dart": ["Killed"], "b.dart": ["Killed"]})
        self.assertEqual(self.run_compare(r, exp({"a.dart": {"detected": 1}})).code, 1)
        r = rep({"a.dart": ["Killed"]})
        e = exp({"a.dart": {"detected": 1}, "b.dart": {"detected": 1}})
        self.assertEqual(self.run_compare(r, e).code, 1)

    def test_empty_files_matches_empty_report(self):
        self.assertEqual(self.run_compare({"files": {}}, exp({})).code, 0)

    def test_absent_without_report_passes(self):
        e = {"exit": 3, "report": "absent"}
        self.assertEqual(self.run_compare(None, e, code=3).code, 0)

    def test_absent_with_report_is_setup_error(self):
        e = {"exit": 3, "report": "absent"}
        self.assertEqual(self.run_compare(rep({}), e, code=3).code, 2)

    def test_present_with_missing_or_unreadable_report_is_setup_error(self):
        self.assertEqual(self.run_compare(None, exp()).code, 2)
        self.assertEqual(self.run_compare("{not json", exp()).code, 2)

    def test_unexpected_exit_code_fails(self):
        for code in (1, 3, 4, 64):
            res = self.run_compare(rep({}), exp(), code=code)
            self.assertEqual(res.code, 1, code)

    def test_exit_mismatch_with_absent_report_is_fail_not_setup_error(self):
        e = {"exit": 3, "report": "absent"}
        self.assertEqual(self.run_compare(None, e, code=64).code, 1)

    def test_killed_by_matching_passes(self):
        r = rep({"a.dart": [("Killed", ["t1"])]}, {"test/a_test.dart": ["t1", "t2"]})
        e = exp({"a.dart": {"detected": 1}}, killedBy={"a.dart": ["test/a_test.dart"]})
        self.assertEqual(self.run_compare(r, e).code, 0)

    def test_killed_by_missing_killer_fails(self):
        r = rep({"a.dart": [("Killed", ["t1"])]},
                {"test/a_test.dart": ["t1"], "test/b_test.dart": ["t2"]})
        e = exp({"a.dart": {"detected": 1}},
                killedBy={"a.dart": ["test/a_test.dart", "test/b_test.dart"]})
        res = self.run_compare(r, e)
        self.assertEqual(res.code, 1)
        self.assertIn("b_test.dart", "\n".join(res.failures))

    def test_no_killed_by_in_oracle_is_not_checked(self):
        r = rep({"a.dart": [("Killed", ["t1"])]}, {"test/a_test.dart": ["t1"]})
        self.assertEqual(self.run_compare(r, exp({"a.dart": {"detected": 1}})).code, 0)

    def test_missing_warning_fails_extra_tolerated(self):
        e = exp(warnings=["stale ignore"])
        self.assertEqual(self.run_compare(rep({}), e, stderr="warning: stale ignore x\n"
                                          "warning: other\n").code, 0)
        self.assertEqual(self.run_compare(rep({}), e, stderr="warning: other\n").code, 1)

    def test_warning_must_be_on_a_warning_line(self):
        e = exp(warnings=["stale"])
        self.assertEqual(self.run_compare(rep({}), e, stderr="info: stale\n").code, 1)

    def test_durations_and_ids_ignored(self):
        r = rep({"a.dart": ["Killed"]})
        r["files"]["a.dart"]["mutants"][0]["duration"] = 12345
        r["files"]["a.dart"]["mutants"][0]["id"] = "zzz"
        self.assertEqual(self.run_compare(r, exp({"a.dart": {"detected": 1}})).code, 0)

    def test_newly_survived_counts_from_stderr(self):
        e = exp(newlySurvived=2, newSurvivors=1)
        err = "newly survived: k1\nnewly survived: k2\n"
        out = "1 new mutants survived (not in baseline)\n"
        self.assertEqual(self.run_compare(rep({}), e, stderr=err, stdout=out).code, 0)
        self.assertEqual(self.run_compare(rep({}), e, stderr=err, stdout="").code, 1)


class RecordTest(unittest.TestCase):
    def record(self, report, code=0, stderr="", stdout="", killed_by=False):
        with tempfile.TemporaryDirectory() as d:
            rp = None
            if report is not None:
                rp = os.path.join(d, "r.json")
                with open(rp, "w") as f:
                    json.dump(report, f)
            ep, op = os.path.join(d, "e.txt"), os.path.join(d, "o.txt")
            open(ep, "w").write(stderr)
            open(op, "w").write(stdout)
            doc = check.record(rp, code, ep, op, killed_by)
            out = os.path.join(d, "expected.json")
            with open(out, "w") as f:
                json.dump(doc, f)
            round_trip = check.compare(rp, out, code, ep, op)
            return doc, round_trip

    def test_round_trips_with_report(self):
        r = rep({"a.dart": ["Killed", "Survived"]})
        doc, rt = self.record(r, stderr="warning: stale ignore\n")
        self.assertEqual(doc["report"], "present")
        self.assertEqual(doc["files"], {"a.dart": {"detected": 1, "Survived": 1}})
        self.assertEqual(rt.code, 0, rt.failures)

    def test_round_trips_with_report_absent(self):
        doc, rt = self.record(None, code=3)
        self.assertEqual(doc, {"exit": 3, "report": "absent"})
        self.assertEqual(rt.code, 0, rt.failures)

    def test_no_absolute_path_or_user_name(self):
        err = ("warning: stale ignore in C:/Users/bob/proj/a.dart\n"
               "warning: unknown glob in /home/bob/proj/a.dart\n")
        doc, rt = self.record(rep({}), stderr=err)
        text = json.dumps(doc)
        self.assertNotIn("bob", text)
        self.assertNotIn("Users", text)
        self.assertNotIn("/home", text)
        self.assertEqual(rt.code, 0, rt.failures)

    def test_killed_by_recorded_on_request(self):
        r = rep({"a.dart": [("Killed", ["t1"])]}, {"test/a_test.dart": ["t1"]})
        doc, rt = self.record(r, killed_by=True)
        self.assertEqual(doc["killedBy"], {"a.dart": ["test/a_test.dart"]})
        self.assertEqual(rt.code, 0, rt.failures)
        self.assertNotIn("killedBy", self.record(r)[0])

    def test_ratchet_counts_recorded(self):
        doc, rt = self.record(rep({}), code=5, stderr="newly survived: k1\n",
                              stdout="1 new mutants survived (not in baseline)\n")
        self.assertEqual((doc["newlySurvived"], doc["newSurvivors"]), (1, 1))
        self.assertEqual(rt.code, 0, rt.failures)


if __name__ == "__main__":
    unittest.main()
