"""The weekly Verifier sweep's IDEs (release spec 8): the oldest (2025.3) and the newest release of every product the
plugin claims, plus the newest EAP of IntelliJ IDEA and PyCharm when it is newer than their newest release.

    python3 .github/scripts/ide_matrix.py [--github-output]

Prints a JSON list of Plugin Verifier notations (`IU-2026.3.2`, `IU-271.1234.5`); with --github-output also writes
`ides=<json>` to $GITHUB_OUTPUT. Reads the public JetBrains and Android Studio release feeds only.
"""
import json
import os
import re
import sys
import urllib.request

# JetBrains product code -> Plugin Verifier type.
PRODUCTS = {"IIU": "IU", "PCP": "PY", "WS": "WS", "PS": "PS", "GO": "GO", "CL": "CL", "RD": "RD", "RM": "RM",
            "DB": "DB", "RR": "RR"}
EAP = ("IIU", "PCP")
OLDEST = "2025.3"
ANDROID_OLDEST = "AI-2025.3.1.7"
# What a notation may look like: the feeds are external input and the workflow passes each one to a shell.
NOTATION = re.compile(r"[A-Z]{2}-[0-9][0-9.]*")


def fetch(url):
    request = urllib.request.Request(url, headers={"User-Agent": "release-ci"})
    with urllib.request.urlopen(request, timeout=60) as response:
        return response.read().decode("utf-8")


def latest(code, kind):
    data = json.loads(fetch(f"https://data.services.jetbrains.com/products/releases?code={code}&latest=true&type={kind}"))
    releases = next(iter(data.values()), [])
    return releases[0] if releases else None


def build_key(build):
    return tuple(int(p) for p in re.findall(r"\d+", build or "0"))


def android_newest():
    feed = fetch("https://jb.gg/android-studio-releases-list.xml")
    for item in re.findall(r"<item>.*?</item>", feed, re.S):
        if re.search(r"<channel>Release</channel>", item):
            return "AI-" + re.search(r"<version>(.*?)</version>", item).group(1)
    raise SystemExit("no Android Studio release in the feed")


def main(argv):
    ides = []
    for code, kind in PRODUCTS.items():
        release = latest(code, "release")
        ides += [f"{kind}-{OLDEST}", f"{kind}-{release['version']}"]
        if code in EAP:
            eap = latest(code, "eap")
            if eap and build_key(eap["build"]) > build_key(release["build"]):
                ides.append(f"{kind}-{eap['build']}")
    ides += [ANDROID_OLDEST, android_newest()]
    ides = list(dict.fromkeys(ides))
    bad = [ide for ide in ides if not NOTATION.fullmatch(ide)]
    if bad:
        raise SystemExit(f"not a Plugin Verifier notation from the feeds: {bad!r}")
    print(json.dumps(ides))
    if "--github-output" in argv:
        with open(os.environ["GITHUB_OUTPUT"], "a", encoding="utf-8") as out:
            out.write(f"ides={json.dumps(ides)}\n")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
