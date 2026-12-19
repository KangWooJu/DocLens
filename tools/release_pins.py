"""Pinned plugin files against GitHub Release assets (check C4), and the pin writer of the release workflow.

The pinned files are plugin.json (version), .mcp.json (version paths) and assets.lock (URL, bytes, sha256 per asset).
Asset hashes exist only after the tagged build, so the pinned values change only in a pin PR after the release.
assets.lock holds pinned values only. The other two also hold settings and descriptions, which change like any other file.

C4 report, PR CI (report only):
    python3 tools/release_pins.py report [--base-ref <branch>] [--head-ref <branch>] [<changed file>...]
pin-check, release workflow on pull requests into main (blocking):
    python3 tools/release_pins.py pin-check [--added <pinned file>]... <changed file>...
    Passes at once when no pinned file changed, and when the PR adds all three with placeholders (the first sync into main).
    When assets.lock did not change, the PR is not a pin PR: the version, start paths and channel URL must still fit assets.lock.
    Otherwise only the pinned files may change, and every asset must match
    the published Release of that version (size, digest) and answer 200 without a token.
pin, release workflow after the Release is published:
    python3 tools/release_pins.py pin <tag>
    Writes the three files from the Release API, then runs the pin-check checks on them.

GH_TOKEN, when set, is sent to api.github.com only (rate limit); asset URLs are always fetched without it.
Standard library only.
"""

import argparse
import json
import os
import re
import sys
import urllib.error
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
REPO = "KangWooJu/DocLens"
CHANNEL_URL = f"https://github.com/{REPO}/releases/download"
PLUGIN_JSON = "plugin/.claude-plugin/plugin.json"
MCP_JSON = "plugin/.mcp.json"
ASSETS_LOCK = "plugin/scripts/assets.lock"
PINNED = (PLUGIN_JSON, MCP_JSON, ASSETS_LOCK)
MODEL_CONTRACT = "embedding-onnx/src/main/resources/io/github/kangwooju/doclens/embedding/onnx/multilingual-e5-small.json"
PLACEHOLDER = "0.0.0-unpinned"
RUNTIME_PLATFORMS = ("osx-aarch64", "linux-x64", "linux-aarch64")
LOCAL_PLATFORM = "win-x64"
DATA_VERSION = re.compile(r"\$\{CLAUDE_PLUGIN_DATA\}/([^/\"]+)/")
SHA256 = re.compile(r"^[0-9a-f]{64}$")


def lock_rows(text):
    """Data rows of assets.lock as lists of 7 fields; CR and comments dropped."""
    lines = text.replace("\r", "").split("\n")
    return [line.split() for line in lines if line.strip() and not line.lstrip().startswith("#")]


def release_url(version, name):
    return f"{CHANNEL_URL}/v{version}/{name}"


def expected_assets(version):
    """{(group, platform): (asset name, data path)} of the release-asset rows."""
    assets = {
        ("runtime", platform): (f"doclens-runtime-{version}-{platform}.tar.gz", f"{version}/runtime")
        for platform in RUNTIME_PLATFORMS
    }
    assets[("server", "any")] = (f"mcp-server-{version}.jar", f"{version}/app/mcp-server.jar")
    return assets


def check_files(root):
    """Version, lock rows and problems of the three pinned files; placeholders are allowed only with the placeholder version."""
    problems = []
    version = json.loads((root / PLUGIN_JSON).read_text(encoding="utf-8")).get("version", "")
    mcp_text = (root / MCP_JSON).read_text(encoding="utf-8")
    mcp_versions = set(DATA_VERSION.findall(mcp_text))
    if mcp_versions != {version}:
        problems.append((MCP_JSON, f"version paths {sorted(mcp_versions)} differ from plugin.json {version!r}"))
    else:
        # the same data paths as in the lock rows, whose paths are checked below
        server = json.loads(mcp_text)["mcpServers"]["doclens"]
        data = f"${{CLAUDE_PLUGIN_DATA}}/{version}"
        start = [f"{data}/runtime/bin/java", "-jar", f"{data}/app/mcp-server.jar"]
        if [server["command"], *server["args"]] != start:
            problems.append((MCP_JSON, f"expected to start {' '.join(start)}"))
        if server["env"].get("DOCLENS_CHANNEL_URL") != CHANNEL_URL:
            problems.append((MCP_JSON, f"expected DOCLENS_CHANNEL_URL {CHANNEL_URL}"))
    rows = lock_rows((root / ASSETS_LOCK).read_text(encoding="utf-8"))
    unpinned = version == PLACEHOLDER
    assets = expected_assets(version)
    seen = set()
    for row in rows:
        if len(row) != 7:
            problems.append((ASSETS_LOCK, f"row with {len(row)} fields: {' '.join(row)}"))
            continue
        group, platform, kind, size, sha256, url, path = row
        seen.add((group, platform))
        if (group, platform) in assets:
            name, data_path = assets[(group, platform)]
            if (kind, url, path) != ("tar" if group == "runtime" else "file", release_url(version, name), data_path):
                problems.append((ASSETS_LOCK, f"{group} {platform}: expected {release_url(version, name)} into {data_path}"))
            if not unpinned and not (size.isdigit() and SHA256.match(sha256)):
                problems.append((ASSETS_LOCK, f"{group} {platform}: bytes {size!r} and sha256 {sha256!r} are not pinned"))
        elif (group, platform) == ("runtime", LOCAL_PLATFORM):
            if (kind, size, sha256, url, path) != ("local", "-", "-", "-", f"{version}/runtime"):
                problems.append((ASSETS_LOCK, f"runtime {LOCAL_PLATFORM}: expected `local - - - {version}/runtime`"))
        elif group != "model":
            problems.append((ASSETS_LOCK, f"unexpected row {group} {platform}"))
    missing = (set(assets) | {("runtime", LOCAL_PLATFORM)}) - seen
    if missing:
        problems.append((ASSETS_LOCK, f"missing rows {sorted(missing)}"))
    problems += check_model_rows(root, [row for row in rows if len(row) == 7 and row[0] == "model"])
    return version, rows, problems


def check_model_rows(root, rows):
    """Model rows name the contract's model, revision and files with the contract's sha256."""
    contract = json.loads((root / MODEL_CONTRACT).read_text(encoding="utf-8"))
    base = f"https://huggingface.co/{contract['model']}/resolve/{contract['revision']}/"
    expected = {file: digest.removeprefix("sha256:") for file, digest in contract["files"].items()}
    actual = {}
    problems = []
    for _, platform, kind, size, sha256, url, path in rows:
        file = url.removeprefix(base)
        if platform != "any" or kind != "file" or not url.startswith(base) or not path.endswith(f"/{file}") or not size.isdigit():
            problems.append((ASSETS_LOCK, f"model row {url}: expected {base}<file>, a byte size and a path ending in the file"))
        actual[file] = sha256
    if actual != expected:
        problems.append((ASSETS_LOCK, f"model rows {actual} differ from {MODEL_CONTRACT} {expected}"))
    return problems


def github_api(path):
    request = urllib.request.Request(f"https://api.github.com/{path}", headers={"Accept": "application/vnd.github+json"})
    if os.environ.get("GH_TOKEN"):
        request.add_header("Authorization", f"Bearer {os.environ['GH_TOKEN']}")
    with urllib.request.urlopen(request, timeout=60) as response:
        return json.load(response)


def reach(url):
    """Final HTTP status of an unauthenticated HEAD request, redirects followed."""
    try:
        with urllib.request.urlopen(urllib.request.Request(url, method="HEAD"), timeout=60) as response:
            return response.status
    except urllib.error.HTTPError as error:
        return error.code


def release_assets(version, api=github_api):
    """{asset name: (size, sha256)} of the published Release v<version>; drafts are not visible here."""
    release = api(f"repos/{REPO}/releases/tags/v{version}")
    return {asset["name"]: (asset["size"], (asset.get("digest") or "").removeprefix("sha256:")) for asset in release["assets"]}


def check_release(version, rows, assets, status=reach):
    """Each release-asset row equals the Release asset; every URL answers 200 without a token."""
    problems = []
    for group, platform, kind, size, sha256, url, _ in rows:
        if kind == "local":
            continue
        if group != "model":
            name = url.rsplit("/", 1)[-1]
            if assets.get(name) != (int(size) if size.isdigit() else size, sha256):
                problems.append((name, f"lock {size} {sha256} differs from Release v{version} {assets.get(name, 'missing')}"))
        code = status(url)
        if code != 200:
            problems.append((url, f"HTTP {code} without a token"))
    return problems


def pin_check(root, changed, api=github_api, status=reach, added=()):
    changed_pins = set(changed) & set(PINNED)
    if not changed_pins:
        return "No pinned file changed; nothing to check.\n", []
    if changed_pins == set(PINNED) <= set(added):
        # the first sync into main adds the pinned files; they must still be placeholders, the pin PR follows the release
        version, _, problems = check_files(root)
        if version != PLACEHOLDER:
            problems.append((PLUGIN_JSON, f"pinned files added with version {version!r}; the first sync carries placeholders only"))
        return "Pinned files added with placeholders (first sync before the first release); nothing published to check.\n", problems
    version, rows, file_problems = check_files(root)
    if ASSETS_LOCK not in changed_pins and version != PLACEHOLDER:
        # no new pin: assets.lock names the version, so a version or path edited alone fails the static checks
        return f"assets.lock unchanged; {', '.join(sorted(changed_pins))} must keep v{version}.\n", file_problems
    problems = [(path, "only the pinned files may change in a pin PR") for path in sorted(set(changed) - set(PINNED))]
    problems += file_problems
    if version == PLACEHOLDER:
        problems.append((PLUGIN_JSON, "placeholder version in a PR into main"))
    elif not file_problems:
        problems += check_release(version, rows, release_assets(version, api), status)
    return f"Pinned files for v{version}: {', '.join(sorted(changed_pins))} changed.\n", problems


def pin(root, tag, api=github_api, status=reach):
    """Writes the three files for the published Release <tag>; separators and other lines stay as they are."""
    version = tag.removeprefix("v")
    assets = release_assets(version, api)
    plugin = root / PLUGIN_JSON
    text = plugin.read_text(encoding="utf-8")
    old = json.loads(text)["version"]
    plugin.write_text(re.sub(r'("version"\s*:\s*")[^"]*(")', rf"\g<1>{version}\g<2>", text, count=1), encoding="utf-8")
    mcp = root / MCP_JSON
    mcp.write_text(
        mcp.read_text(encoding="utf-8").replace(f"${{CLAUDE_PLUGIN_DATA}}/{old}/", f"${{CLAUDE_PLUGIN_DATA}}/{version}/"),
        encoding="utf-8",
    )
    expected = expected_assets(version)
    lock = root / ASSETS_LOCK
    lines = []
    for line in lock.read_text(encoding="utf-8").split("\n"):
        parts = re.split(r"(\s+)", line)
        fields = parts[::2]
        if line.lstrip().startswith("#") or len([field for field in fields if field]) != 7:
            lines.append(line)
            continue
        offset = 1 if fields[0] == "" else 0
        group, platform = fields[offset], fields[offset + 1]
        if (group, platform) in expected:
            name, data_path = expected[(group, platform)]
            size, sha256 = assets[name]
            values = {3: str(size), 4: sha256, 5: release_url(version, name), 6: data_path}
        elif (group, platform) == ("runtime", LOCAL_PLATFORM):
            values = {6: f"{version}/runtime"}
        else:
            values = {}
        for index, field in values.items():
            parts[2 * (offset + index)] = field
        lines.append("".join(parts))
    lock.write_text("\n".join(lines), encoding="utf-8")
    return pin_check(root, PINNED, api, status)


def report(root, changed, base_ref, head_ref):
    """C4 in PR CI: the static checks, plus a warning when a PR into dev changes assets.lock."""
    if not (root / PLUGIN_JSON).exists():
        return "## Pinned plugin files (C4, report only)\n\nNo plugin files yet.\n", []
    version, _, problems = check_files(root)
    if base_ref == "dev" and head_ref != "main" and ASSETS_LOCK in changed:
        problems.append((ASSETS_LOCK, "changed in a PR into dev; pinned values change only in a pin PR into main"))
    state = "placeholder (before the first release)" if version == PLACEHOLDER else f"v{version}"
    return f"## Pinned plugin files (C4, report only)\n\n- Version: {state}\n", problems


def table(text, problems):
    if not problems:
        return text + "\nNo problems.\n"
    rows = [f"| `{item}` | {detail} |" for item, detail in problems]
    return text + "\n| Item | Problem |\n| --- | --- |\n" + "\n".join(rows) + "\n"


def main(argv):
    command, args = argv[0], argv[1:]
    if command == "report":
        parser = argparse.ArgumentParser(prog="release_pins.py report")
        parser.add_argument("--base-ref", default="")
        parser.add_argument("--head-ref", default="")
        parser.add_argument("changed", nargs="*")
        options = parser.parse_args(args)
        text, problems = report(ROOT, options.changed, options.base_ref, options.head_ref)
    elif command == "pin-check":
        parser = argparse.ArgumentParser(prog="release_pins.py pin-check")
        parser.add_argument("--added", action="append", default=[])
        parser.add_argument("changed", nargs="*")
        options = parser.parse_args(args)
        text, problems = pin_check(ROOT, options.changed, added=options.added)
    elif command == "pin":
        text, problems = pin(ROOT, args[0])
    else:
        raise SystemExit(__doc__)
    print(table(text, problems), end="")
    return 1 if problems else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
