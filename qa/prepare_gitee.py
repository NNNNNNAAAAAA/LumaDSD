"""Stage each channel's newest GitHub APKs. No credentials or uploads."""
import hashlib
import json
from pathlib import Path
import re
import shutil
import urllib.request

ROOT = Path(__file__).resolve().parents[1]
REPO = "NNNNNNAAAAAA/LumaDSD"
API = "https://api.github.com/repos/" + REPO + "/releases"
TAG = re.compile(r"v([0-9]{1,6})\.([0-9]{1,6})\.([0-9]{1,6})(?:-(rc|beta)\.([0-9]{1,6}))?")


def rank(release):
    match = TAG.fullmatch(release.get("tag_name", ""))
    if not match or release.get("draft") is not False or release.get("prerelease") is not bool(match[4]):
        return ()
    return (*map(int, match.groups()[:3]), {"beta": 0, "rc": 1, None: 2}[match[4]], int(match[5] or 0))


def prepare(release, testing=False):
    tag = release["tag_name"]
    if not rank(release) or (release["prerelease"] and not testing):
        raise ValueError("Unexpected release channel")
    manifest = dict(tag_name=tag, draft=False, prerelease=release["prerelease"], assets=[])
    for abi in ("tv32", "tv64", "mobile64"):
        name = f"LumaDSD-{abi}-{tag[1:]}.apk"
        asset, = [a for a in release["assets"] if a["name"] == name]
        apk = ROOT / "dist" / name
        size = apk.stat().st_size
        sha = "sha256:" + hashlib.sha256(apk.read_bytes()).hexdigest()
        if not 0 < size < 100_000_000 or asset["size"] != size or asset["digest"] != sha:
            raise ValueError("Missing or different APK: " + name)
        manifest["assets"].append(dict(name=name, size=size, digest=sha))
    folder = ROOT / "dist" / "gitee" / tag
    folder.mkdir(parents=True, exist_ok=True)
    for asset in manifest["assets"]:
        shutil.copyfile(ROOT / "dist" / asset["name"], folder / asset["name"])
    name = "testing.json" if testing else "latest.json"
    (folder / name).write_text(json.dumps(manifest, indent=2) + "\n", encoding="utf-8")
    print("Verified 3 APKs and", name, folder)


if __name__ == "__main__":
    with urllib.request.urlopen(API + "/latest", timeout=20) as response:
        prepare(json.load(response))
    with urllib.request.urlopen(API + "?per_page=30", timeout=20) as response:
        prepare(max(json.load(response), key=rank), testing=True)
