"""SHA-256 of the PIT listener jar inside a built plugin zip, next to a freshly built jar (release spec 14).

    python3 .github/scripts/bundled_listener_sha.py <plugin.zip> [<rebuilt listener jar>]

The plugin zip holds the controller's jar, which holds bundled-adapters/pit/files.zip, which holds
lib/pit-listener-<version>.jar. Prints that jar's name and SHA-256. With a second argument, exit 1 unless the
rebuilt jar has the same name and SHA-256.
"""
import hashlib
import io
import os
import sys
import zipfile

ADAPTER_ZIP = "bundled-adapters/pit/files.zip"


def bundled_listener(plugin_zip):
    with zipfile.ZipFile(plugin_zip) as plugin:
        for name in plugin.namelist():
            if not name.endswith(".jar"):
                continue
            with zipfile.ZipFile(io.BytesIO(plugin.read(name))) as jar:
                if ADAPTER_ZIP not in jar.namelist():
                    continue
                with zipfile.ZipFile(io.BytesIO(jar.read(ADAPTER_ZIP))) as files:
                    listeners = [n for n in files.namelist() if n.startswith("lib/pit-listener-") and n.endswith(".jar")]
                    if len(listeners) != 1:
                        raise SystemExit(f"expected one lib/pit-listener-*.jar in {name}!{ADAPTER_ZIP}, found {listeners}")
                    return os.path.basename(listeners[0]), files.read(listeners[0])
    raise SystemExit(f"no jar in {plugin_zip} holds {ADAPTER_ZIP}")


def main(argv):
    name, data = bundled_listener(argv[0])
    sha = hashlib.sha256(data).hexdigest()
    print(f"bundled {name} {sha}")
    if len(argv) < 2:
        return 0
    with open(argv[1], "rb") as f:
        rebuilt = hashlib.sha256(f.read()).hexdigest()
    print(f"rebuilt {os.path.basename(argv[1])} {rebuilt}")
    if os.path.basename(argv[1]) != name or rebuilt != sha:
        print("FAIL the rebuilt listener differs from the jar in the plugin zip")
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
