"""python -m unittest tool/mutation/validation/test_validate.py  (from mobile/app)

Drives validate.sh on a stub fixture with a fake launcher standing in for mutation-controller.
"""
import json
import os
import shutil
import subprocess
import tempfile
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
VALIDATE = os.path.join(HERE, "validate.sh").replace("\\", "/")


def find_bash():
    """Git Bash on Windows (PATH may resolve `bash` to WSL), else the first bash on PATH."""
    env = os.environ.get("VALIDATE_BASH")
    if env:
        return env
    git = shutil.which("git")
    if git and os.name == "nt":
        d = os.path.dirname(git)
        for _ in range(4):
            for sub in (("bin", "bash.exe"), ("usr", "bin", "bash.exe")):
                candidate = os.path.join(d, *sub)
                if os.path.exists(candidate):
                    return candidate
            d = os.path.dirname(d)
    return "bash"


BASH = find_bash()

REPORT = {"files": {"lib/pricing.dart": {"mutants": [{"id": "1", "status": "Killed"}]}}}
EXPECTED = {"exit": 0, "report": "present", "files": {"lib/pricing.dart": {"detected": 1}}}

DESCRIPTOR = {
    "id": "dart_mutant", "adapter": "fake",
    "extract": {"include": ["bin/**"], "buildOutput": []},
    "prerequisites": [], "questions": [],
    "workspace": {"sources": {"include": ["lib/**/*.dart"], "exclude": []},
                  "adapter": {"run": ["x"], "capabilities": []}},
}

FAKE_LAUNCHER = """#!/usr/bin/env bash
out=""
while [ $# -gt 0 ]; do
  if [ "$1" = "--report-out" ]; then out="$2"; fi
  shift
done
[ -n "${FAKE_MARKER:-}" ] && echo ran >> "$FAKE_MARKER"
[ -n "${FAKE_REPORT:-}" ] && cp "$FAKE_REPORT" "$out"
[ -n "${FAKE_DUMP:-}" ] && cp .mutation-controller.local.json "$FAKE_DUMP"
[ -n "${FAKE_STRAY:-}" ] && echo x > stray.txt
[ -n "${FAKE_STRAY_DIR:-}" ] && mkdir -p stray_dir && echo x > "stray_dir/a b.txt"
if [ -n "${FAKE_EXIT_FIRST:-}" ] && [ ! -e "$PWD/.first-run-done" ]; then
  touch .first-run-done
  exit "$FAKE_EXIT_FIRST"
fi
[ -n "${FAKE_STDERR:-}" ] && echo "$FAKE_STDERR" >&2
exit "${FAKE_EXIT:-0}"
"""

PATCH = """--- a/lib/pricing.dart
+++ b/lib/pricing.dart
@@ -1 +1 @@
-int total() => 1;
+int total() => 2;
"""


def entry(sid, requires=(), not_applicable=None):
    return {"id": sid, "intent": "i", "deliberateGaps": [], "units": [
        {"unit": "Pricing", "method": "total"}], "requires": list(requires),
        "notApplicable": not_applicable or {}}


class ValidateTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.mkdtemp().replace("\\", "/")
        self.addCleanup(shutil.rmtree, self.tmp, True)
        self.fx = f"{self.tmp}/fx"
        self.stub = f"{self.fx}/stub"
        self.desc = f"{self.tmp}/desc"
        self.src = f"{self.tmp}/adapters"
        self.marker = f"{self.tmp}/marker"
        self.launcher = f"{self.tmp}/fake-launcher.sh"
        self.report = f"{self.tmp}/report.json"
        self.write(self.launcher, FAKE_LAUNCHER)
        self.write(self.report, REPORT)
        self.write(f"{self.desc}/dart_mutant.json", DESCRIPTOR)
        self.write(f"{self.src}/fake/bin/run.sh", "echo")
        self.catalogue = f"{self.tmp}/catalogue.json"
        self.write(self.catalogue, {"scenarios": [entry("kill")]})
        self.scenario = {"id": "kill", "workspace": "shop", "target": "lib/pricing.dart"}
        self.write(f"{self.stub}/lib/pricing.dart", "int total() => 1;\n")
        # the wizard gitignores its local file, so the fixture commits its content as wizard-local.json
        self.write(f"{self.stub}/.gitignore", ".mutation/\n.mutation-controller.local.json\n")
        self.write(f"{self.stub}/wizard-local.json", {"workspaces": [{"name": "shop", "jobs": 2}]})
        self.write(f"{self.stub}/.mutation-controller.json", {"workspaces": [{"name": "shop", "adapter": DESCRIPTOR["workspace"]["adapter"]}]})
        other = json.loads(json.dumps(DESCRIPTOR))
        other["id"] = other["adapter"] = "pit"
        other["workspace"]["adapter"]["capabilities"] = ["mutantTarget"]
        self.write(f"{self.desc}/pit-maven.json", other)  # declares a capability the catalogue may require
        self.write(f"{self.stub}/expected/dart_mutant/kill.json", EXPECTED)
        self.write(f"{self.stub}/patches/p.patch", PATCH)
        self.env_extra = {"FAKE_REPORT": self.report, "FAKE_MARKER": self.marker}

    def write(self, path, content):
        os.makedirs(os.path.dirname(path), exist_ok=True)
        with open(path, "w", newline="\n") as f:
            f.write(content if isinstance(content, str) else json.dumps(content))

    def commit_fixture(self):
        self.write(f"{self.stub}/scenarios.json",
                   {"adapter": "dart_mutant", "scenarios": [self.scenario]})
        for cmd in (["init", "-q"], ["add", "-A"],
                    ["-c", "user.email=t@example.invalid", "-c", "user.name=t",
                     "commit", "-q", "-m", "fixture"]):
            subprocess.run(["git"] + cmd, cwd=self.stub, check=True)

    def validate(self, *args, launcher=None, **env):
        full = {**os.environ, **self.env_extra, **{k: str(v) for k, v in env.items()}}
        cmd = [BASH, VALIDATE, "--fixtures", self.fx, "--catalogue", self.catalogue,
               "--descriptors", self.desc, "--adapters-src", self.src,
               "--launcher", launcher or self.launcher, *args]
        return subprocess.run(cmd, capture_output=True, text=True, env=full)

    def ran_controller(self):
        return os.path.exists(self.marker)

    def test_bash_syntax(self):
        done = subprocess.run([BASH, "-n", VALIDATE], capture_output=True, text=True)
        self.assertEqual(done.returncode, 0, done.stderr)

    def test_matching_run_passes_and_leaves_the_fixture_clean(self):
        self.commit_fixture()
        done = self.validate()
        self.assertEqual((done.returncode, done.stdout.strip()), (0, "PASS kill"), done.stderr)
        status = subprocess.run(["git", "status", "--porcelain"], cwd=self.stub,
                                capture_output=True, text=True)
        self.assertEqual(status.stdout, "")

    def test_corrupted_expected_file_fails(self):
        self.write(f"{self.stub}/expected/dart_mutant/kill.json",
                   dict(EXPECTED, files={"lib/pricing.dart": {"Survived": 1}}))
        self.commit_fixture()
        done = self.validate()
        self.assertEqual(done.returncode, 1, done.stderr)
        self.assertIn("FAIL kill", done.stdout)

    def test_unexpected_controller_exit_is_a_fail_not_a_driver_error(self):
        self.commit_fixture()
        for code in (1, 64):
            done = self.validate(FAKE_EXIT=code, FAKE_REPORT="")
            self.assertEqual(done.returncode, 1, (code, done.stderr))
            self.assertIn("FAIL kill", done.stdout)

    def test_missing_tool_exits_2_naming_it(self):
        d = json.loads(json.dumps(DESCRIPTOR))
        d["prerequisites"] = [{"id": "t", "kind": "tool", "command": ["no-such-tool-xyz", "-v"]}]
        self.write(f"{self.desc}/dart_mutant.json", d)
        self.commit_fixture()
        done = self.validate()
        self.assertEqual(done.returncode, 2)
        self.assertIn("no-such-tool-xyz", done.stderr)

    def test_missing_launcher_exits_2(self):
        self.commit_fixture()
        done = self.validate(launcher=f"{self.tmp}/nope.sh")
        self.assertEqual(done.returncode, 2)
        self.assertIn("launcher", done.stderr)

    def test_adapter_not_extracted_exits_2(self):
        shutil.rmtree(f"{self.src}/fake")
        self.commit_fixture()
        done = self.validate()
        self.assertEqual(done.returncode, 2)
        self.assertIn("not extracted", done.stderr)
        self.assertFalse(self.ran_controller())

    def test_parity_failure_stops_before_any_scenario(self):
        self.write(self.catalogue, {"scenarios": [entry("kill"), entry("extra")]})
        self.commit_fixture()
        done = self.validate()
        self.assertEqual(done.returncode, 1)
        self.assertIn("extra", done.stderr)
        self.assertNotIn("PASS", done.stdout)
        self.assertFalse(self.ran_controller())

    def test_excluded_scenarios_are_skipped_not_failed(self):
        self.write(self.catalogue, {"scenarios": [
            entry("kill"),
            entry("needs-cap", requires=["capability:mutantTarget"]),
            entry("dart-only", not_applicable={"dart_mutant": "not on this adapter"})]})
        self.commit_fixture()
        done = self.validate()
        self.assertEqual(done.returncode, 0, done.stderr)
        self.assertIn("PASS kill", done.stdout)
        self.assertIn("SKIP needs-cap requires capability:mutantTarget", done.stdout)
        self.assertIn("SKIP dart-only not on this adapter", done.stdout)

    def test_overlay_deep_merges_and_keeps_the_wizards_jobs(self):
        self.scenario["overlay"] = {"workspaces": [{"name": "shop", "baselineRuns": 2}]}
        self.commit_fixture()
        dump = f"{self.tmp}/dump.json"
        done = self.validate(FAKE_DUMP=dump)
        self.assertEqual(done.returncode, 0, done.stderr)
        merged = json.load(open(dump))
        self.assertEqual(merged["workspaces"], [{"name": "shop", "jobs": 2, "baselineRuns": 2}])

    def test_disabled_scenario_prints_a_skip_line(self):
        self.write(self.catalogue, {"scenarios": [entry("kill"), entry("off", not_applicable={"dart_mutant": "n/a"})]})
        self.scenario["id"] = "kill"
        self.commit_fixture()
        done = self.validate()
        self.assertIn("SKIP off n/a", done.stdout)

    def test_scenario_filter_on_a_not_applicable_scenario_is_a_skip(self):
        self.write(self.catalogue, {"scenarios": [
            entry("kill"), entry("dart-only", not_applicable={"dart_mutant": "not here"})]})
        self.commit_fixture()
        done = self.validate("--scenario", "dart-only")
        self.assertEqual((done.returncode, done.stdout.strip()), (0, "SKIP dart-only not here"), done.stderr)

    def test_unjudged_step_with_a_bad_exit_is_a_fail(self):
        self.scenario["steps"] = [{"run": True}, {"run": True}]
        self.commit_fixture()
        done = self.validate(FAKE_EXIT_FIRST=1)
        self.assertEqual(done.returncode, 1, done.stderr)
        self.assertIn("FAIL kill run step 1 exited 1", done.stdout)

    def test_stray_untracked_directory_before_a_diff_step_exits_2(self):
        self.scenario["steps"] = [{"run": True},
                                  {"run": True, "flags": ["--since", "HEAD~1"]}]
        self.commit_fixture()
        done = self.validate(FAKE_STRAY_DIR=1)
        self.assertEqual(done.returncode, 2, done.stdout)
        self.assertIn("stray", done.stderr)

    def test_unknown_scenario_exits_2(self):
        self.commit_fixture()
        done = self.validate("--scenario", "ghost")
        self.assertEqual(done.returncode, 2)

    def test_stray_untracked_file_before_a_diff_step_exits_2(self):
        self.scenario["steps"] = [{"run": True},
                                  {"run": True, "flags": ["--since", "HEAD~1"]}]
        self.commit_fixture()
        done = self.validate(FAKE_STRAY=1)
        self.assertEqual(done.returncode, 2, done.stdout)
        self.assertIn("stray", done.stderr)

    def test_patch_before_a_diff_step_is_allowed(self):
        self.scenario["steps"] = [{"patch": "patches/p.patch"},
                                  {"run": True, "flags": ["--since", "HEAD~1"]}]
        self.commit_fixture()
        done = self.validate()
        self.assertEqual((done.returncode, done.stdout.strip()), (0, "PASS kill"), done.stderr)


class CommittedPatchesTest(unittest.TestCase):
    """Every scenario's patch chain applies to the committed fixture, so drift fails here and not mid-run."""

    def test_every_scenario_patch_chain_applies(self):
        for fixture in ("dart", "jvm", "dotnet"):
            root = os.path.join(HERE, fixture)
            with open(os.path.join(root, "scenarios.json"), encoding="utf-8") as f:
                scenarios = json.load(f)["scenarios"]
            tracked = subprocess.run(["git", "ls-files", "-z", "--", "."], cwd=root, capture_output=True,
                                     check=True).stdout.decode("utf-8").split("\0")
            for sc in scenarios:
                patches = [s["patch"] for s in sc.get("steps", []) if "patch" in s]
                if not patches:
                    continue
                with tempfile.TemporaryDirectory() as tmp:
                    for rel in filter(None, tracked):
                        dst = os.path.join(tmp, rel)
                        os.makedirs(os.path.dirname(dst), exist_ok=True)
                        shutil.copyfile(os.path.join(root, rel), dst)
                    for patch in patches:
                        done = subprocess.run(["git", "apply", os.path.join(root, patch)], cwd=tmp,
                                              capture_output=True, text=True)
                        self.assertEqual(done.returncode, 0, f"{fixture}/{sc['id']}: {patch}: {done.stderr}")


if __name__ == "__main__":
    unittest.main()
