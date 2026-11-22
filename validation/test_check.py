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


if __name__ == "__main__":
    unittest.main()
