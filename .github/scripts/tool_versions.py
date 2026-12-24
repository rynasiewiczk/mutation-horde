"""Newest published versions of the tools the contract matrix covers (release spec 13), from the public registries.

    python3 .github/scripts/tool_versions.py [--github-output]

Prints `key=value` lines (and appends them to $GITHUB_OUTPUT with --github-output):
  pit_newest_130     newest PIT 1.30.x          pit_newest          newest PIT release
  snet_newest_5      newest Stryker.NET 5.x     snet_newest         newest Stryker.NET release
  sjs_newest_10      newest StrykerJS 10.x      sjs_newest          newest StrykerJS release
  dart_mutant_newest newest dart_mutant GitHub release
Pre-releases are left out. Reads only; nothing is installed or run.
"""
import json
import os
import re
import sys
import urllib.request

STABLE = re.compile(r"^\d+\.\d+\.\d+$")


def fetch(url):
    request = urllib.request.Request(url, headers={"User-Agent": "release-ci", "Accept": "application/json"})
    with urllib.request.urlopen(request, timeout=60) as response:
        return response.read().decode("utf-8")


def key(version):
    return tuple(int(p) for p in version.split("."))


def newest(versions, prefix=""):
    candidates = [v for v in versions if STABLE.match(v) and v.startswith(prefix)]
    if not candidates:
        raise SystemExit(f"no stable version with prefix '{prefix}' in {sorted(versions)[-10:]}")
    return max(candidates, key=key)


def pit_versions():
    xml = fetch("https://repo1.maven.org/maven2/org/pitest/pitest/maven-metadata.xml")
    return re.findall(r"<version>([^<]+)</version>", xml)


def stryker_net_versions():
    return json.loads(fetch("https://api.nuget.org/v3-flatcontainer/dotnet-stryker/index.json"))["versions"]


def stryker_js_versions():
    return list(json.loads(fetch("https://registry.npmjs.org/@stryker-mutator%2fcore"))["versions"].keys())


def dart_mutant_newest():
    tag = json.loads(fetch("https://api.github.com/repos/Nimblesite/dart_mutant/releases/latest"))["tag_name"]
    return tag.removeprefix("v")


def main(argv):
    pit, snet, sjs = pit_versions(), stryker_net_versions(), stryker_js_versions()
    values = {
        "pit_newest_130": newest(pit, "1.30."),
        "pit_newest": newest(pit),
        "snet_newest_5": newest(snet, "5."),
        "snet_newest": newest(snet),
        "sjs_newest_10": newest(sjs, "10."),
        "sjs_newest": newest(sjs),
        "dart_mutant_newest": dart_mutant_newest(),
    }
    # The registries are external input and the workflows expand these values in a shell: plain versions only.
    bad = {k: v for k, v in values.items() if not re.fullmatch(r"[0-9]+(\.[0-9]+)*([-+][0-9A-Za-z.]+)?", v or "")}
    if bad:
        raise SystemExit(f"not a plain version from the registries: {bad!r}")
    lines = [f"{k}={v}" for k, v in values.items()]
    print("\n".join(lines))
    if "--github-output" in argv:
        with open(os.environ["GITHUB_OUTPUT"], "a", encoding="utf-8") as out:
            out.write("\n".join(lines) + "\n")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
