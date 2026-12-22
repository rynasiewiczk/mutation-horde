"""Nightly link check (release spec 20): follows every http(s) link in the published docs and every in-IDE docs link
(DocsLinks templates resolved at main), and reports the broken ones. Python standard library only.

    python3 .github/scripts/check_links.py [--report FILE] [--list]

Exit 0 when every link answers, 1 when one is broken (the report lists them), 2 on a usage or setup error. --list
prints the links it would check and checks none. Run from the repository root.
"""
import concurrent.futures
import pathlib
import re
import sys
import time
import urllib.error
import urllib.request

ROOT = pathlib.Path(".")
# The docs a reader of the repository or the Marketplace page sees; the conductor tracks are working notes.
SOURCES = ["README.md", "CONTEXT.md", "docs/**/*.md", "adapters/*/README.md"]
SKIPPED_DIRS = {"conductor_tracks", "conductor_tracks_completed", "node_modules", "build"}
DOCS_LINKS = ROOT / "core/src/main/kotlin/pl/rynasiewicz/mutationtesting/release/DocsLinks.kt"

URL = re.compile(r"""https?://[^\s<>"'`)\]]+""")
# Placeholders and examples, not links: hosts that never resolve, and templates still holding a variable.
NOT_A_LINK = re.compile(r"""://(localhost|127\.0\.0\.1|0\.0\.0\.0|[^/]*example\.(com|org|invalid))|[{}$<>]""")
# 429: the host is up and limits us; 403 from these hosts means they refuse robots, not that the page is gone.
OK = {200, 206, 429}
ROBOT_WALLED = ("marketplace.visualstudio.com", "www.npmjs.com", "stackoverflow.com")
ATTEMPTS = 3
TIMEOUT = 30


def doc_files():
    files = []
    for pattern in SOURCES:
        files += [p for p in sorted(ROOT.glob(pattern)) if p.is_file() and not SKIPPED_DIRS.intersection(p.parts)]
    return list(dict.fromkeys(files))


def doc_links():
    """{url: [file, ...]} for every link in the docs."""
    found = {}
    for path in doc_files():
        for match in URL.finditer(path.read_text(encoding="utf-8")):
            url = match.group(0).rstrip(".,;:!?*_")
            if not NOT_A_LINK.search(url):
                found.setdefault(url, []).append(str(path).replace("\\", "/"))
    return found


def ide_links():
    """The DocsLinks templates resolved at main, as a local build links them."""
    text = DOCS_LINKS.read_text(encoding="utf-8")
    repo = re.search(r'const val REPOSITORY = "([^"]+)"', text)
    paths = re.findall(r'"\$REPOSITORY/blob/\$TAG/([^"]+)"', text)
    if not repo or not paths:
        raise SystemExit(f"error: no REPOSITORY or link templates in {DOCS_LINKS}")
    return {f"{repo.group(1)}/blob/main/{p}": [f"{DOCS_LINKS} (in-IDE link)"] for p in paths}


def status(url):
    """The final HTTP status of url, or an error text. HEAD first, GET when a host refuses HEAD."""
    last = "no answer"
    for attempt in range(ATTEMPTS):
        for method in ("HEAD", "GET"):
            request = urllib.request.Request(url, method=method, headers={"User-Agent": "docs-link-check"})
            try:
                with urllib.request.urlopen(request, timeout=TIMEOUT) as response:
                    return response.status
            except urllib.error.HTTPError as e:
                last = e.code
                if e.code not in (403, 405, 501):
                    break
            except (urllib.error.URLError, TimeoutError, ConnectionError) as e:
                last = str(getattr(e, "reason", e))
                break
        if last in OK or (isinstance(last, int) and 400 <= last < 500 and last != 429):
            return last
        time.sleep(2 ** attempt)
    return last


def broken(url, result):
    if result in OK:
        return False
    return not (result == 403 and any(host in url for host in ROBOT_WALLED))


def main(argv):
    if not DOCS_LINKS.is_file():
        print("error: run from the repository root", file=sys.stderr)
        return 2
    links = {**doc_links(), **ide_links()}
    if "--list" in argv:
        print("\n".join(sorted(links)))
        return 0
    with concurrent.futures.ThreadPoolExecutor(max_workers=8) as pool:
        results = dict(zip(links, pool.map(status, links)))
    bad = {url: result for url, result in results.items() if broken(url, result)}
    lines = [f"Checked {len(links)} links in {len(doc_files())} files and the in-IDE docs links; {len(bad)} broken."]
    if bad:
        lines += ["", "| Link | Result | Found in |", "|---|---|---|"]
        lines += [f"| {url} | {bad[url]} | {', '.join(sorted(set(links[url])))} |" for url in sorted(bad)]
    report = "\n".join(lines) + "\n"
    print(report)
    if "--report" in argv:
        pathlib.Path(argv[argv.index("--report") + 1]).write_text(report, encoding="utf-8")
    return 1 if bad else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
