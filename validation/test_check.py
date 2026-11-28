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
        r = rep({"a.dart": ["Killed", "Timeout"] + ["Survived"] * 2 + ["NoCoverage"] * 3
                            + ["CompileError"] * 4 + ["RuntimeError"] * 5 + ["Ignored"] * 6})
        e = exp({"a.dart": {"detected": 2, "Survived": 2, "NoCoverage": 3,
                            "CompileError": 4, "RuntimeError": 5, "Ignored": 6}})
        self.assertEqual(self.run_compare(r, e).code, 0)

    def test_files_star_does_not_assert_the_histogram(self):
        r = rep({"a.dart": ["Killed", "Survived"]})
        self.assertEqual(self.run_compare(r, {"exit": 0, "report": "present", "files": "*"}).code, 0)

    def test_stderr_contains_passes_and_fails(self):
        e = exp({"a.dart": {"detected": 1}})
        e["stderrContains"] = ["the run timed out"]
        r = rep({"a.dart": ["Killed"]})
        self.assertEqual(self.run_compare(r, e, stderr="incomplete: the run timed out").code, 0)
        res = self.run_compare(r, e, stderr="incomplete: something else")
        self.assertEqual(res.code, 1)
        self.assertIn("the run timed out", " ".join(res.failures))

    def test_stdout_contains_passes_and_fails(self):
        e = exp({"a.dart": {"detected": 1}})
        e["stdoutContains"] = ["deliberately red"]
        r = rep({"a.dart": ["Killed"]})
        self.assertEqual(self.run_compare(r, e, stdout="x: deliberately red [E]").code, 0)
        self.assertEqual(self.run_compare(r, e, stdout="nothing").code, 1)

    def test_stdout_lacks_fails_when_present(self):
        e = exp({"a.dart": {"detected": 1}})
        e["stdoutLacks"] = ["mapping from history"]
        r = rep({"a.dart": ["Killed"]})
        self.assertEqual(self.run_compare(r, e, stdout="nothing").code, 0)
        self.assertEqual(self.run_compare(r, e, stdout="x mapping from history").code, 1)

    def test_intent_without_reason_matches_on_status_alone(self):
        e = exp({"a.dart": {"detected": 1}})
        e["intents"] = [{"file": "a.dart", "status": "Timeout"}]
        self.assertEqual(self.run_compare(rep({"a.dart": ["Timeout"]}), e).code, 0)
        self.assertEqual(self.run_compare(rep({"a.dart": ["Killed"]}), e).code, 1)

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

    def test_wrong_exit_with_missing_report_is_fail_not_setup_error(self):
        # a crashed run (exit 64) writes no report; that is the run failing, not the driver
        self.assertEqual(self.run_compare(None, exp(), code=64).code, 1)
        self.assertEqual(self.run_compare(rep({}), {"exit": 3, "report": "absent"}, code=0).code, 1)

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

    def test_warnings_absent_and_stderr_lacks(self):
        e = exp(warningsAbsent=["not re-run"], stderrLacks=["boom"])
        nl = "\n"
        self.assertEqual(self.run_compare(rep({}), e, stderr="warning: other" + nl).code, 0)
        self.assertEqual(self.run_compare(rep({}), e, stderr="warning: x was not re-run" + nl).code, 1)
        self.assertEqual(self.run_compare(rep({}), e, stderr="boom" + nl).code, 1)
        # only a warning line counts for warningsAbsent
        self.assertEqual(
            self.run_compare(rep({}), exp(warningsAbsent=["not re-run"]), stderr="not re-run" + nl).code, 0)

    def test_newly_survived_counts_from_stderr(self):
        e = exp(newlySurvived=2, newSurvivors=1)
        err = "newly survived: k1\nnewly survived: k2\n"
        out = "1 new mutants survived (not in baseline)\n"
        self.assertEqual(self.run_compare(rep({}), e, stderr=err, stdout=out).code, 0)
        self.assertEqual(self.run_compare(rep({}), e, stderr=err, stdout="").code, 1)


class IntentTest(CompareTest):
    """Intent assertions: a status at a file whose reason names its source."""

    run_compare = CompareTest.run_compare

    def reported(self, status, reason):
        r = rep({"lib/math_util.dart": [status]})
        r["files"]["lib/math_util.dart"]["mutants"][0]["statusReason"] = reason
        return r

    def intent(self, **kw):
        base = {"file": "lib/math_util.dart", "status": "Ignored", "reasonContains": "mutation-ignore.json#0"}
        base.update(kw)
        return [base]

    def judge(self, status, reason, intents):
        return self.run_compare(self.reported(status, reason),
                                exp({"lib/math_util.dart": {"Ignored" if status == "Ignored" else "detected": 1}},
                                    intents=intents))

    def test_status_and_source_both_right_passes(self):
        res = self.judge("Ignored", "equivalent (ignored by mutation-ignore.json#0)", self.intent())
        self.assertEqual((res.code, res.failures), (0, []))

    def test_right_status_wrong_source_fails_naming_file_and_source(self):
        res = self.judge("Ignored", "equivalent (ignored by lib/math_util.dart:2)", self.intent())
        self.assertEqual(res.code, 1)
        self.assertIn("lib/math_util.dart", " ".join(res.failures))
        self.assertIn("mutation-ignore.json#0", " ".join(res.failures))

    def test_right_source_wrong_status_fails(self):
        res = self.judge("Killed", "mutation-ignore.json#0", self.intent())
        self.assertEqual(res.code, 1)

    def test_audit_intent_killed_no_longer_needed(self):
        res = self.judge("Killed", "ignore lib/math_util.dart:2 no longer needed",
                         self.intent(status="Killed", reasonContains="no longer needed"))
        self.assertEqual((res.code, res.failures), (0, []))

    def test_a_file_with_no_matching_mutant_fails(self):
        res = self.judge("Ignored", "mutation-ignore.json#0", self.intent(file="lib/other.dart"))
        self.assertEqual(res.code, 1)
        self.assertIn("lib/other.dart", " ".join(res.failures))

    def test_no_intents_in_the_oracle_is_not_checked(self):
        res = self.judge("Ignored", "anything", [])
        self.assertEqual(res.code, 0)

    def test_a_malformed_intent_is_a_driver_error(self):
        for bad in ({"file": "a"}, "x", [{"file": "a"}], [3], [{"file": "a", "status": "Ignored", "reasonContains": 3}]):
            res = self.judge("Ignored", "r", bad)
            self.assertEqual(res.code, 2, bad)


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


import shutil  # noqa: E402
import subprocess  # noqa: E402


def descriptor(caps=(), commands=("run",), include=("lib/**/*.dart",), exclude=()):
    adapter = {c: ["x"] for c in commands}
    adapter["capabilities"] = list(caps)
    return {"id": "x", "workspace": {
        "sources": {"include": list(include), "exclude": list(exclude)},
        "adapter": adapter}}


def cat_entry(sid, units=(("Pricing", "total"),), requires=(), not_applicable=None):
    return {"id": sid, "intent": "i", "deliberateGaps": [],
            "units": [{"unit": u, "method": m} for u, m in units],
            "requires": list(requires), "notApplicable": not_applicable or {}}


class ParityTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, self.tmp, True)
        os.makedirs(os.path.join(self.tmp, "desc"))
        os.makedirs(os.path.join(self.tmp, "fx"))
        self.put("desc/pit-maven.json", descriptor(caps=["mutantTarget"]))  # declares the capability

    def put(self, rel, content=""):
        path = os.path.join(self.tmp, rel)
        os.makedirs(os.path.dirname(path), exist_ok=True)
        with open(path, "w") as f:
            f.write(content if isinstance(content, str) else json.dumps(content))
        return path

    def descriptor(self, adapter="dart_mutant", **kw):
        self.put("desc/%s.json" % adapter, descriptor(**kw))

    def catalogue(self, *entries):
        return self.put("catalogue.json", {"scenarios": list(entries)})

    def fixture(self, name, adapter, ids, files):
        self.put("fx/%s/scenarios.json" % name, manifest(
            *[scenario(id=i) for i in ids], adapter=adapter))
        for f in files:
            self.put("fx/%s/%s" % (name, f))
        root = os.path.join(self.tmp, "fx", name)
        subprocess.run(["git", "init", "-q"], cwd=root, check=True)
        subprocess.run(["git", "add", "-A"], cwd=root, check=True)

    def run_parity(self, cat):
        return check.parity(cat, os.path.join(self.tmp, "fx"), os.path.join(self.tmp, "desc"))

    def config(self, adapter_block):
        return {"configVersion": 1, "workspaces": [{"name": "shop", "adapter": adapter_block}]}

    def test_config_matching_the_descriptor_passes(self):
        d = descriptor(caps=["audit", "ignores"], commands=("run",))
        d["adapter"] = "dm"
        d["workspace"]["adapter"]["run"] = ["dart", "${adapterDir}/bin/a.dart", "--package", "${answer:package}"]
        self.put("desc/dart_mutant.json", d)
        cat = self.catalogue(cat_entry("kill"))
        self.fixture("dart", "dart_mutant", ["kill"], ["lib/pricing.dart"])
        block = dict(d["workspace"]["adapter"])
        block["run"] = ["dart", "${workspaceRoot}/.mutation/adapters/dm/bin/a.dart", "--package", "shop"]
        self.put("fx/dart/.mutation-controller.json", self.config(block))
        res = self.run_parity(cat)
        self.assertEqual((res.code, res.failures), (0, []))

    def test_config_missing_a_descriptor_capability_fails(self):
        d = descriptor(caps=["audit", "ignores"], commands=("run",))
        self.put("desc/dart_mutant.json", d)
        cat = self.catalogue(cat_entry("kill"))
        self.fixture("dart", "dart_mutant", ["kill"], ["lib/pricing.dart"])
        block = dict(d["workspace"]["adapter"])
        block["capabilities"] = ["audit"]
        self.put("fx/dart/.mutation-controller.json", self.config(block))
        res = self.run_parity(cat)
        self.assertEqual(res.code, 1)
        self.assertTrue(any("capabilities" in f and "ignores" in f for f in res.failures), res.failures)

    def test_config_with_an_extra_or_missing_key_fails(self):
        d = descriptor(caps=[], commands=("run",))
        d["workspace"]["adapter"]["mutantRunMutatesInPlace"] = True
        self.put("desc/dart_mutant.json", d)
        cat = self.catalogue(cat_entry("kill"))
        self.fixture("dart", "dart_mutant", ["kill"], ["lib/pricing.dart"])
        block = {k: v for k, v in d["workspace"]["adapter"].items() if k != "mutantRunMutatesInPlace"}
        block["extra"] = 1
        self.put("fx/dart/.mutation-controller.json", self.config(block))
        failures = self.run_parity(cat).failures
        self.assertTrue(any("mutantRunMutatesInPlace" in f for f in failures), failures)
        self.assertTrue(any("extra" in f for f in failures), failures)

    def test_consistent_passes(self):
        self.descriptor()
        cat = self.catalogue(cat_entry("kill"))
        self.fixture("dart", "dart_mutant", ["kill"], ["lib/pricing.dart", "test/a_test.dart"])
        res = self.run_parity(cat)
        self.assertEqual((res.code, res.failures), (0, []))

    def test_missing_catalogue_id_fails_naming_scenario_and_fixture(self):
        self.descriptor()
        cat = self.catalogue(cat_entry("kill"), cat_entry("survive", (("Discount", "rate"),)))
        self.fixture("dart", "dart_mutant", ["kill"],
                     ["lib/pricing.dart", "lib/discount.dart"])
        res = self.run_parity(cat)
        self.assertEqual(res.code, 1)
        text = " ".join(res.failures)
        self.assertIn("survive", text)
        self.assertIn("dart", text)

    def test_unknown_id_in_fixture_fails(self):
        self.descriptor()
        cat = self.catalogue(cat_entry("kill"))
        self.fixture("dart", "dart_mutant", ["kill", "ghost"], ["lib/pricing.dart"])
        res = self.run_parity(cat)
        self.assertEqual(res.code, 1)
        self.assertIn("ghost", " ".join(res.failures))

    def test_missing_unit_file_fails_including_second_of_pair(self):
        self.descriptor()
        cat = self.catalogue(cat_entry("pair", (("Audit", "log"), ("Checkout", "run"))))
        self.fixture("dart", "dart_mutant", ["pair"], ["lib/audit.dart"])
        res = self.run_parity(cat)
        self.assertEqual(res.code, 1)
        self.assertIn("lib/checkout.dart", " ".join(res.failures))

    def test_orphan_source_file_fails(self):
        self.descriptor()
        cat = self.catalogue(cat_entry("kill"))
        self.fixture("dart", "dart_mutant", ["kill"], ["lib/pricing.dart", "lib/stray.dart"])
        res = self.run_parity(cat)
        self.assertEqual(res.code, 1)
        self.assertIn("lib/stray.dart", " ".join(res.failures))

    def test_untracked_file_is_not_an_orphan(self):
        self.descriptor()
        cat = self.catalogue(cat_entry("kill"))
        self.fixture("dart", "dart_mutant", ["kill"], ["lib/pricing.dart"])
        self.put("fx/dart/lib/untracked.dart")
        self.assertEqual(self.run_parity(cat).code, 0)

    def test_non_source_files_are_not_orphans(self):
        self.descriptor(exclude=("**/*.g.dart",))
        cat = self.catalogue(cat_entry("kill"))
        self.fixture("dart", "dart_mutant", ["kill"],
                     ["lib/pricing.dart", "lib/pricing.g.dart", "test/a_test.dart",
                      "pubspec.yaml", ".gitignore"])
        self.assertEqual(self.run_parity(cat).code, 0)

    def test_absent_id_excluded_by_capability_passes(self):
        self.descriptor()
        cat = self.catalogue(cat_entry("kill"),
                             cat_entry("confirm", (("Discount", "rate"),),
                                       requires=["capability:mutantTarget"]))
        self.fixture("dart", "dart_mutant", ["kill"], ["lib/pricing.dart"])
        self.assertEqual(self.run_parity(cat).code, 0)

    def test_absent_id_excluded_by_command_passes(self):
        self.descriptor()
        cat = self.catalogue(cat_entry("kill"),
                             cat_entry("out", (("Shipping", "fee"),),
                                       requires=["command:listImports"]))
        self.fixture("dart", "dart_mutant", ["kill"], ["lib/pricing.dart"])
        self.assertEqual(self.run_parity(cat).code, 0)

    def test_absent_id_excluded_by_not_applicable_passes(self):
        self.descriptor()
        cat = self.catalogue(cat_entry("kill"),
                             cat_entry("ign", (("MathUtil", "abs"),),
                                       not_applicable={"dart_mutant": "no such machinery"}))
        self.fixture("dart", "dart_mutant", ["kill"], ["lib/pricing.dart"])
        self.assertEqual(self.run_parity(cat).code, 0)

    def test_not_applicable_for_a_descriptor_that_meets_requires_fails_naming_both(self):
        self.descriptor(caps=["mutantTarget"])
        self.put("desc/pit-gradle.json", descriptor(caps=["mutantTarget"]))
        cat = self.catalogue(cat_entry("kill"),
                             cat_entry("ign", (("MathUtil", "abs"),), requires=["capability:mutantTarget"],
                                       not_applicable={"pit-gradle": "no machinery yet"}))
        self.fixture("dart", "dart_mutant", ["kill", "ign"], ["lib/pricing.dart", "lib/math_util.dart"])
        res = self.run_parity(cat)
        self.assertEqual(res.code, 1)
        text = " ".join(res.failures)
        self.assertIn("ign", text)
        self.assertIn("pit-gradle", text)
        self.assertIn("capability:mutantTarget", text)

    def test_not_applicable_for_a_descriptor_lacking_requires_still_passes(self):
        self.descriptor(caps=["mutantTarget"])
        self.put("desc/pit-gradle.json", descriptor(caps=[]))
        cat = self.catalogue(cat_entry("kill"),
                             cat_entry("ign", (("MathUtil", "abs"),), requires=["capability:mutantTarget"],
                                       not_applicable={"pit-gradle": "no machinery yet"}))
        self.fixture("dart", "dart_mutant", ["kill", "ign"], ["lib/pricing.dart", "lib/math_util.dart"])
        self.assertEqual(self.run_parity(cat).code, 0)

    def test_an_entry_without_requires_keeps_its_plain_exemption(self):
        self.descriptor()
        self.put("desc/pit-gradle.json", descriptor())
        cat = self.catalogue(cat_entry("kill"),
                             cat_entry("ign", (("MathUtil", "abs"),), not_applicable={"pit-gradle": "no machinery"}))
        self.fixture("dart", "dart_mutant", ["kill", "ign"], ["lib/pricing.dart", "lib/math_util.dart"])
        self.assertEqual(self.run_parity(cat).code, 0)

    def test_descriptor_gaining_capability_or_command_flips_result(self):
        cat = self.catalogue(cat_entry("kill"),
                             cat_entry("confirm", (("Discount", "rate"),),
                                       requires=["capability:mutantTarget"]),
                             cat_entry("imp", (("Shipping", "fee"),),
                                       requires=["command:listImports"]))
        self.fixture("dart", "dart_mutant", ["kill"], ["lib/pricing.dart"])
        self.descriptor()
        self.assertEqual(self.run_parity(cat).code, 0)
        self.descriptor(caps=["mutantTarget"])
        res = self.run_parity(cat)
        self.assertEqual(res.code, 1)
        self.assertIn("confirm", " ".join(res.failures))
        self.descriptor(commands=("run", "listImports"))
        res = self.run_parity(cat)
        self.assertEqual(res.code, 1)
        self.assertIn("imp", " ".join(res.failures))

    def test_unknown_capability_or_command_in_requires_exits_2(self):
        self.descriptor()
        self.fixture("dart", "dart_mutant", ["kill"], ["lib/pricing.dart"])
        for req in ("capability:mutantTarge", "command:run", "command:capabilities"):
            cat = self.catalogue(cat_entry("kill"), cat_entry("x", requires=[req]))
            self.assertEqual(self.run_parity(cat).code, 2, req)

    def test_disabled_applicable_scenario_fails_parity(self):
        self.descriptor()
        cat = self.catalogue(cat_entry("kill"))
        self.put("fx/dart/scenarios.json", manifest(scenario(enabled=False)))
        self.put("fx/dart/lib/pricing.dart")
        root = os.path.join(self.tmp, "fx", "dart")
        subprocess.run(["git", "init", "-q"], cwd=root, check=True)
        subprocess.run(["git", "add", "-A"], cwd=root, check=True)
        res = self.run_parity(cat)
        self.assertEqual(res.code, 1)
        self.assertIn("disabled", " ".join(res.failures))

    def test_malformed_inputs_exit_2(self):
        self.descriptor()
        self.fixture("dart", "dart_mutant", ["kill"], ["lib/pricing.dart"])
        self.assertEqual(self.run_parity(self.put("bad.json", "{nope")).code, 2)
        self.assertEqual(self.run_parity(self.put("bad2.json", {"scenarios": [{"id": "x"}]})).code, 2)
        cat = self.catalogue(cat_entry("kill", requires=["bogus"]))
        self.assertEqual(self.run_parity(cat).code, 2)
        cat = self.catalogue(cat_entry("kill"))
        self.put("fx/dart/scenarios.json", "{nope")
        self.assertEqual(self.run_parity(cat).code, 2)

    def test_unreadable_descriptor_exits_2(self):
        cat = self.catalogue(cat_entry("kill"))
        self.fixture("dart", "dart_mutant", ["kill"], ["lib/pricing.dart"])
        self.assertEqual(self.run_parity(cat).code, 2)
        self.put("desc/dart_mutant.json", "{nope")
        self.assertEqual(self.run_parity(cat).code, 2)

    def test_name_mapping_rules(self):
        m = check.unit_path
        self.assertEqual(m("dart_mutant", "MathUtil"), "lib/math_util.dart")
        self.assertEqual(m("dart_mutant", "nested/deep/Tax"), "lib/nested/deep/tax.dart")
        self.assertEqual(m("pit-maven", "MathUtil"), "src/main/java/shop/MathUtil.java")
        self.assertEqual(m("pit-maven", "nested/deep/Tax"),
                         "src/main/java/shop/nested/deep/Tax.java")
        self.assertEqual(m("stryker-net", "MathUtil"), "src/Shop/MathUtil.cs")
        self.assertEqual(m("stryker-net", "nested/deep/Tax"), "src/Shop/Nested/Deep/Tax.cs")

    def test_deep_unit_maps_in_a_fixture(self):
        self.descriptor()
        cat = self.catalogue(cat_entry("deep", (("nested/deep/Tax", "rate"),)))
        self.fixture("dart", "dart_mutant", ["deep"], ["lib/nested/deep/tax.dart"])
        self.assertEqual(self.run_parity(cat).code, 0)


class ReviewFixesCompareTest(unittest.TestCase):
    def run_compare(self, report, expected, code=0, stderr="", stdout=""):
        return CompareTest.run_compare(self, report, expected, code, stderr, stdout)

    def test_extra_killer_test_fails(self):
        r = rep({"a.dart": [("Killed", ["t1", "t2"])]},
                {"test/a_test.dart": ["t1"], "test/b_test.dart": ["t2"]})
        e = exp({"a.dart": {"detected": 1}}, killedBy={"a.dart": ["test/a_test.dart"]})
        res = self.run_compare(r, e)
        self.assertEqual(res.code, 1)
        self.assertIn("unexpected killer test test/b_test.dart", " ".join(res.failures))

    def test_ignore_guard_runtime_error_is_its_own_class(self):
        r = rep({"a.dart": ["RuntimeError"]})
        r["files"]["a.dart"]["mutants"][0]["statusReason"] = "tested despite matching ignore"
        self.assertEqual(self.run_compare(r, exp({"a.dart": {"IgnoreGuard": 1}})).code, 0)
        self.assertEqual(self.run_compare(r, exp({"a.dart": {"RuntimeError": 1}})).code, 1)

    def test_wrong_shape_report_is_a_driver_error(self):
        with tempfile.TemporaryDirectory() as d:
            r, e = os.path.join(d, "r.json"), os.path.join(d, "e.json")
            open(r, "w").close()
            with open(r, "w") as f:
                f.write("[]")
            with open(e, "w") as f:
                json.dump(exp(), f)
            self.assertEqual(check.main(["compare", r, e, "--exit", "0"]), 2)

    def test_zero_newly_survived_is_recorded_after_a_ratchet_summary(self):
        with tempfile.TemporaryDirectory() as d:
            ep, op = os.path.join(d, "e.txt"), os.path.join(d, "o.txt")
            with open(ep, "w") as f:
                f.write("")
            with open(op, "w") as f:
                f.write("0 new mutants survived (not in baseline)\n")
            doc = check.record(None, 0, ep, op)
        self.assertEqual((doc["newlySurvived"], doc["newSurvivors"]), (0, 0))


class DriverHelpersTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, self.tmp, True)
        self.fx = os.path.join(self.tmp, "fx")
        self.scratch = os.path.join(self.tmp, "scratch")
        self.desc = os.path.join(self.tmp, "desc")
        self.src = os.path.join(self.tmp, "src")
        for d in (self.fx, self.scratch, self.desc, self.src):
            os.makedirs(d)

    def put(self, path, content=""):
        full = os.path.join(self.tmp, path)
        os.makedirs(os.path.dirname(full), exist_ok=True)
        with open(full, "w", newline="\n") as f:
            f.write(content if isinstance(content, str) else json.dumps(content))
        return full

    def git_init(self, root):
        subprocess.run(["git", "init", "-q"], cwd=root, check=True)
        subprocess.run(["git", "add", "-A"], cwd=root, check=True)

    def fixture(self, scenarios, files=None, adapter="dart_mutant"):
        self.put("fx/scenarios.json", manifest(*scenarios, adapter=adapter))
        for rel, content in (files or {}).items():
            self.put("fx/" + rel, content)
        self.git_init(self.fx)

    def descriptor(self, extract=None, **kw):
        d = descriptor(**{k: v for k, v in kw.items() if k in ("caps", "commands", "include", "exclude")})
        d["adapter"] = "fake"
        d["extract"] = extract or {"include": ["bin/**"], "buildOutput": []}
        d["prerequisites"] = kw.get("prerequisites", [])
        d["questions"] = kw.get("questions", [])
        self.put("desc/dart_mutant.json", d)
        return d

    def prepare(self):
        check.prepare_scratch(self.fx, "kill", self.scratch, self.desc, self.src)

    def test_toggle_renames_the_opt_in_file(self):
        self.descriptor()
        self.put("src/fake/bin/run", "x")
        self.fixture([scenario(toggles=["broken"])],
                     {"test/broken_test.dart.toggle-broken": "t", "test/ok_test.dart": "t"})
        self.prepare()
        self.assertTrue(os.path.exists(os.path.join(self.scratch, "test", "broken_test.dart")))
        self.assertFalse(os.path.exists(
            os.path.join(self.scratch, "test", "broken_test.dart.toggle-broken")))

    def test_toggle_without_a_file_is_an_error(self):
        self.descriptor()
        self.put("src/fake/bin/run", "x")
        self.fixture([scenario(toggles=["flaky"])], {"lib/a.dart": ""})
        with self.assertRaises(check.ManifestError):
            self.prepare()

    def test_ignore_variant_replaces_the_ignore_file(self):
        self.descriptor()
        self.put("src/fake/bin/run", "x")
        self.fixture([scenario(ignore="stale")],
                     {"mutation-ignore.json": "{}", "ignore-variants/stale.json": '{"v": 1}'})
        self.prepare()
        with open(os.path.join(self.scratch, "mutation-ignore.json")) as f:
            self.assertEqual(json.load(f), {"v": 1})

    def test_missing_ignore_variant_is_an_error(self):
        self.descriptor()
        self.put("src/fake/bin/run", "x")
        self.fixture([scenario(ignore="nope")], {"lib/a.dart": ""})
        with self.assertRaises(check.ManifestError):
            self.prepare()

    def test_wizard_local_is_the_overlay_base_and_ignored_files_are_not_copied(self):
        self.descriptor()
        self.put("src/fake/bin/run", "x")
        ov = {"workspaces": [{"name": "shop", "baselineRuns": 2}]}
        self.fixture([scenario(overlay=ov)],
                     {".gitignore": ".mutation-controller.local.json\n",
                      "wizard-local.json": {"workspaces": [{"name": "shop", "jobs": 2}]},
                      ".mutation-controller.json": {"workspaces": [{"name": "shop"}]}})
        self.prepare()
        with open(os.path.join(self.scratch, ".mutation-controller.local.json")) as f:
            self.assertEqual(json.load(f)["workspaces"],
                             [{"name": "shop", "jobs": 2, "baselineRuns": 2}])

    def test_overlay_for_an_unknown_workspace_is_an_error(self):
        self.descriptor()
        self.put("src/fake/bin/run", "x")
        ov = {"workspaces": [{"name": "ghost", "baselineRuns": 2}]}
        self.fixture([scenario(overlay=ov)],
                     {".mutation-controller.json": {"workspaces": [{"name": "shop"}]}})
        with self.assertRaises(check.ManifestError):
            self.prepare()

    def extracted(self):
        base = os.path.join(self.scratch, ".mutation", "adapters", "fake")
        return sorted(os.path.relpath(os.path.join(b, f), base).replace(os.sep, "/")
                      for b, _d, fs in os.walk(base) for f in fs)

    def test_extraction_filters_like_the_plugin_bundle(self):
        self.descriptor(extract={"include": ["bin/**", "lib/**", "test/**"],
                                 "buildOutput": ["**/build/**"], "exclude": ["lib/skip.dart"]})
        for rel in ("bin/run", "lib/keep.dart", "lib/skip.dart", "lib/build/out.o",
                    "test/t_test.dart"):
            self.put("src/fake/" + rel, "x")
        subprocess.run(["git", "init", "-q"], cwd=self.src, check=True)
        subprocess.run(["git", "add", "-A"], cwd=self.src, check=True)
        self.put("src/fake/bin/untracked", "x")
        self.fixture([scenario()], {"lib/a.dart": ""})
        self.prepare()
        self.assertEqual(self.extracted(), ["bin/run", "lib/keep.dart"])

    def test_adapter_source_missing_is_not_extracted(self):
        self.descriptor()
        self.fixture([scenario()], {"lib/a.dart": ""})
        with self.assertRaises(check.ManifestError):
            self.prepare()

    def test_setup_commands_expand_placeholders(self):
        d = self.descriptor(prerequisites=[
            {"id": "p", "kind": "file", "install": {
                "command": ["dart", "pub", "get", "--directory", "${adapterDir}"],
                "windows": {"executable": "dart.bat"}, "runBy": "wizard"}},
            {"id": "q", "kind": "file", "install": {"command": ["x"], "runBy": "user"}}],
            questions=[{"id": "package", "defaultFrom": {
                "file": "pubspec.yaml", "pattern": "(?m)^name:\\s*(\\S+)"}}])
        d["workspace"]["adapter"]["prepare"] = ["build", "${workspaceRoot}", "${answer:package}"]
        self.put("desc/dart_mutant.json", d)
        self.put("scratch/pubspec.yaml", "name: shop\n")
        cmds = check.setup_commands("dart_mutant", self.scratch, self.desc)
        adapter_dir = os.path.join(self.scratch, ".mutation", "adapters", "fake")
        first = ["dart.bat" if os.name == "nt" else "dart", "pub", "get", "--directory", adapter_dir]
        self.assertEqual(cmds, [first, ["build", self.scratch, "shop"]])

    def test_steps_carry_per_step_expect_and_expect_exit(self):
        steps = [{"run": True}, {"patch": "p.patch"}, {"commit": True},
                 {"run": True, "expect": "mid", "flags": ["--since", "HEAD~1"]},
                 {"run": True, "expectExit": 3}, {"run": True}]
        self.fixture([scenario(steps=steps, expect="final")])
        got = check.scenario_steps(self.fx, "kill")
        self.assertEqual(got, ["run\t-\t-\t0", "patch\tp.patch", "commit",
                               "run\tmid\t--since 'HEAD~1'\t0", "run\t-\t-\t3", "run\tfinal\t-\t0"])

    def test_deep_merge_null_and_list_replacement(self):
        base = {"a": {"b": 1, "c": 2}, "l": [1, 2], "workspaces": [{"name": "x", "k": 1}]}
        check.deep_merge(base, {"a": {"b": None}, "l": [3],
                                "workspaces": [{"name": "x", "j": 2}, {"name": "y"}]})
        self.assertEqual(base, {"a": {"b": None, "c": 2}, "l": [3],
                                "workspaces": [{"name": "x", "k": 1, "j": 2}, {"name": "y"}]})


class PlanTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, self.tmp, True)
        os.makedirs(os.path.join(self.tmp, "fx"))
        os.makedirs(os.path.join(self.tmp, "desc"))
        for rel, doc in (("desc/dart_mutant.json", descriptor()),
                         ("desc/pit-maven.json", descriptor(caps=["mutantTarget"])),
                         ("fx/scenarios.json", manifest(scenario(), scenario(id="off", enabled=False))),
                         ("catalogue.json", {"scenarios": [
                             cat_entry("kill"), cat_entry("off"),
                             cat_entry("flaky", not_applicable={"dart_mutant": "dart has no such thing"}),
                             cat_entry("confirm", requires=["capability:mutantTarget"])]})):
            with open(os.path.join(self.tmp, rel), "w") as f:
                json.dump(doc, f)

    def plan(self, scenario_id=None):
        return check.plan(os.path.join(self.tmp, "catalogue.json"), os.path.join(self.tmp, "fx"),
                          os.path.join(self.tmp, "desc"), scenario_id)[1]

    def test_full_plan_runs_skips_and_marks_disabled(self):
        self.assertEqual(self.plan(), [
            ("RUN", "kill", ""), ("SKIP", "off", "disabled"),
            ("SKIP", "flaky", "dart has no such thing"),
            ("SKIP", "confirm", "requires capability:mutantTarget")])

    def test_scenario_filter_gives_skip_for_a_not_applicable_scenario(self):
        self.assertEqual(self.plan("flaky"), [("SKIP", "flaky", "dart has no such thing")])

    def test_scenario_filter_runs_a_disabled_scenario_when_named(self):
        self.assertEqual(self.plan("off"), [("RUN", "off", "")])

    def test_unknown_scenario_is_an_error(self):
        with self.assertRaises(check.ManifestError):
            self.plan("ghost")


if __name__ == "__main__":
    unittest.main()
