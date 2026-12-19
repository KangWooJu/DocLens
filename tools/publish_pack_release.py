"""Publish a finished local Build as the public Pack Release pack-<packId> (operator tool, stdlib only).

usage:
  python3 tools/publish_pack_release.py --pack-id spring-boot-4.1.2 --publication 1 \
      --bucket doclens --pipeline-jar pipeline/build/libs/pipeline.jar --target <commit sha> [--dry-run]

Steps, each one stops the run on failure:
  1. Read packs/<packId>/publications/<n>.json, the Pack and <pack object key>.legal-report.json from the local
     S3-compatible store (anonymous GET, the compose S3Mock). Check size and sha256 against the manifest.
     The public channel takes vector Packs only (pack_meta embedding and the VECTOR capability).
  2. Re-run C1 read-only: download the document and include raw objects, run the pipeline LegalRecheckRunner from
     the bootJar, compare with the stored report. Any violation stops the run unless --accept-violations.
  3. LICENSE from pack_meta licenses[].text, which must equal the pinned LICENSE.txt of every source version.
     NOTICE from every sources[] NOTICE (rendered, unchanged), modifications and disclaimer.
  4. Numbering guard: n must be the largest publication-<m>.json of the Release + 1; no asset is ever replaced.
  5. Upload with gh. A new Release is created as a draft with every asset and published last, never as Latest.
     An existing Release gets the Pack first and publication-<n>.json last.
  6. Check every uploaded asset's size and digest through the GitHub API.
--dry-run does 1 to 4 and writes the files into --work without touching the Release.
"""
import argparse, hashlib, json, re, sqlite3, subprocess, sys, tempfile, urllib.error, urllib.parse, urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
LEGAL = ROOT / "pipeline/src/main/resources/legal"
RUNNER = "io.github.kangwooju.doclens.pipeline.pack.runner.LegalRecheckRunner"
PUBLICATION = re.compile(r"publication-([1-9][0-9]*)\.json")
SEPARATOR = "-" * 71


# ---------- pure parts (tests/test_publish_pack_release.py)

def asset_name(object_key):
    """Release asset of a Pack object key, the same mapping as the mcp-server ReleaseChannelHandler."""
    parts = object_key.split("/")
    if len(parts) != 4 or parts[0] != "packs":
        raise ValueError(f"not a pack object key: {object_key}")
    return "publication-" + parts[3] if parts[2] == "publications" else parts[2] + "." + parts[3]


def manifest_key(pack_id, n):
    return f"packs/{pack_id}/publications/{n}.json"


def manifest_problems(manifest, pack_id, n):
    """Why this manifest cannot go to the public channel, empty when it can."""
    problems = []
    if manifest.get("packId") != pack_id:
        problems.append(f"packId {manifest.get('packId')} is not {pack_id}")
    if manifest.get("publicationSequence") != n:
        problems.append(f"publicationSequence {manifest.get('publicationSequence')} is not {n}")
    checksum = manifest.get("checksum", "")
    pattern = rf"packs/{re.escape(pack_id)}/{re.escape(str(manifest.get('buildId')))}/([0-9a-f]{{64}})\.pack"
    match = re.fullmatch(pattern, manifest.get("objectKey", ""))
    if not match or checksum != "sha256:" + match.group(1):
        problems.append(f"objectKey {manifest.get('objectKey')} does not name buildId and checksum {checksum}")
    if not isinstance(manifest.get("sizeBytes"), int) or manifest["sizeBytes"] < 1:
        problems.append("sizeBytes missing")
    return problems


def pack_problems(meta):
    """Why this Pack is not a vector Pack, from pack_meta JSON texts; the manifest embedding field stays null."""
    embedding = json.loads(meta.get("embedding", "null"))
    capabilities = json.loads(meta.get("capabilities", "[]"))
    if isinstance(embedding, dict) and "VECTOR" in capabilities:
        return []
    return ["not a vector Pack (pack_meta embedding null or no VECTOR capability); the public channel takes vector Packs only"]


def next_publication(asset_names):
    """Largest publication-<m>.json among the Release assets + 1, 1 for no Release."""
    numbers = [int(m.group(1)) for name in asset_names if (m := PUBLICATION.fullmatch(name))]
    return max(numbers, default=0) + 1


def license_text(licenses, pinned):
    """Release LICENSE: every licenses[].text, each equal to one pinned LICENSE.txt text."""
    if not licenses:
        raise ValueError("pack_meta licenses is empty")
    for entry in licenses:
        if entry.get("text") not in pinned:
            raise ValueError(f"license {entry.get('spdx')} text differs from the pinned LICENSE.txt copies")
    # One license today; more than one is joined with a separator line, split per file if a reader needs it
    return ("\n" + SEPARATOR + "\n\n").join(entry["text"] for entry in licenses)


def notice_text(pack_id, sources, modifications, disclaimer):
    """Release NOTICE: one section per source version with its rendered NOTICE unchanged, then changes and disclaimer."""
    if not sources:
        raise ValueError("pack_meta sources is empty")
    lines = [f"DocLens Knowledge Pack {pack_id}", "",
             "This Pack contains documentation from the source versions below, converted by DocLens.",
             "Each keeps its own license (see LICENSE). The copyright and license lines of the",
             "individual source files are kept in the Pack metadata (sources[].retainedNotices).", ""]
    for source in sources:
        rendered = source["noticeTemplate"]["rendered"]
        lines += [SEPARATOR, f"{source['project']} {source['exactVersion']}",
                  f"Source: {source['repository']} at tag {source['tag']}, commit {source['commit']}",
                  f"License: {source['license']}", "", rendered if rendered.endswith("\n") else rendered + "\n"]
        terms = source.get("documentCopyTerms")
        if terms:
            # The documentation's own copy terms, pinned unchanged (project plan 43.208 U-1)
            text = terms["text"]
            lines += [f"Documentation copy terms ({terms['path']}):", "", text if text.endswith("\n") else text + "\n"]
    lines += [SEPARATOR, "Changes", "", modifications, "", SEPARATOR, "Disclaimer", "", disclaimer, ""]
    return "\n".join(lines)


# ---------- I/O

def s3_get(base, bucket, key):
    """Object bytes from the local S3-compatible store, None when absent."""
    url = f"{base}/{bucket}/{urllib.parse.quote(key, safe='/')}"
    try:
        with urllib.request.urlopen(url, timeout=60) as response:
            return response.read()
    except urllib.error.HTTPError as error:
        if error.code == 404:
            return None
        raise


def sha256(data):
    return hashlib.sha256(data).hexdigest()


def pack_rows(pack, sql):
    with sqlite3.connect(f"file:{pack}?mode=ro", uri=True) as connection:
        return connection.execute(sql).fetchall()


def gh(*args, check=True):
    result = subprocess.run(["gh", *args], capture_output=True, text=True)
    if check and result.returncode:
        raise RuntimeError(f"gh {' '.join(args[:3])} failed: {result.stderr.strip()[-500:]}")
    return result


def release(repo, tag):
    """{'isDraft', 'assets': [names]} of the Release, None when there is none."""
    result = gh("release", "view", tag, "--repo", repo, "--json", "isDraft,assets", check=False)
    if result.returncode:
        if "not found" in result.stderr.lower():
            return None
        raise RuntimeError(f"gh release view {tag} failed: {result.stderr.strip()[-500:]}")
    data = json.loads(result.stdout)
    return {"isDraft": data["isDraft"], "assets": [asset["name"] for asset in data["assets"]]}


def fail(message):
    print("publish refused: " + message, file=sys.stderr)
    sys.exit(1)


def recheck(args, manifest, pack, report_path, work):
    """C1 read-only: raw objects by sha256 hex into work/raw, LegalRecheckRunner, compare with the stored report."""
    raw = work / "raw"
    raw.mkdir(exist_ok=True)
    report = json.loads(report_path.read_bytes())
    prefix = f"raw/{manifest['project']}/{manifest['exactVersion']}/"
    wanted = {row[0].removeprefix("sha256:"): None for row in pack_rows(pack, "SELECT raw_sha256 FROM documents")}
    wanted.update({include["rawSha256"].removeprefix("sha256:"): include["rawObjectKey"]
                   for include in report.get("includes", [])})
    for hex_, key in wanted.items():
        # Document keys are not in the Pack: the collector names raw objects <sha256 hex>.txt (git-blob) or .html
        body = s3_get(args.s3, args.bucket, key) if key else (
            s3_get(args.s3, args.bucket, prefix + hex_ + ".txt") or s3_get(args.s3, args.bucket, prefix + hex_ + ".html"))
        if body is not None:
            (raw / hex_).write_bytes(body)
    out = work / "legal-recheck.json"
    command = [args.java, f"-Dloader.main={RUNNER}", "-cp", str(args.pipeline_jar),
               "org.springframework.boot.loader.launch.PropertiesLauncher", str(pack), str(report_path), str(raw), str(out)]
    result = subprocess.run(command, capture_output=True, text=True)
    if result.returncode:
        fail(f"LegalRecheckRunner exit {result.returncode}: {result.stderr.strip()[-800:]}")
    rechecked = json.loads(out.read_bytes())
    if rechecked["retainedNotices"] != report.get("retainedNotices"):
        fail(f"retainedNotices {rechecked['retainedNotices']} differ from the stored report {report.get('retainedNotices')}")
    print(f"C1 recheck: {len(rechecked['violations'])} violations (stored report {len(report.get('violations', []))}), "
          f"{len(wanted)} raw objects, retainedNotices {rechecked['retainedNotices']}")
    for violation in rechecked["violations"]:
        print("  " + violation)
    if rechecked["violations"] and not args.accept_violations:
        fail("C1 violations; fix them or pass --accept-violations with the reason recorded")


def legal_files(args, manifest, pack, work):
    meta = {key: json.loads(value) for key, value in pack_rows(
        pack, "SELECT key, value FROM pack_meta WHERE key IN ('sources', 'licenses', 'modifications', 'disclaimer')")}
    missing = {"sources", "licenses", "modifications", "disclaimer"} - meta.keys()
    if missing:
        fail(f"pack_meta has no {sorted(missing)}; build the Pack with the source records (PR4) first")
    pinned = [(LEGAL / f"{s['project']}-{s['exactVersion']}/LICENSE.txt").read_text(encoding="utf-8")
              for s in meta["sources"]]
    try:
        files = {"LICENSE": license_text(meta["licenses"], pinned),
                 "NOTICE": notice_text(args.pack_id, meta["sources"], meta["modifications"], meta["disclaimer"])}
    except ValueError as error:
        fail(str(error))
    for name, text in files.items():
        (work / name).write_text(text, encoding="utf-8", newline="\n")
    return [work / "LICENSE", work / "NOTICE"]


def upload(args, tag, existing, pack_asset, manifest_asset, legal):
    if existing is None:
        notes = args.work / "release-notes.md"
        notes.write_text(
            f"Public Knowledge Pack `{args.pack_id}` for DocLens v0.5.0 and later (vector Pack, not a code release).\n\n"
            f"The server reads it with `DOCLENS_CHANNEL_URL=https://github.com/{args.repo}/releases/download`: "
            f"`publication-<n>.json` manifests and `<buildId>.<sha256>.pack` files. "
            "Published assets are never replaced; a new publication adds `publication-<n+1>.json`.\n\n"
            "`LICENSE` and `NOTICE` cover the documentation inside the Pack.\n", encoding="utf-8")
        gh("release", "create", tag, "--repo", args.repo, "--draft", "--latest=false", "--target", args.target,
           "--title", f"Knowledge Pack {args.pack_id}", "--notes-file", str(notes),
           str(pack_asset), str(manifest_asset), *map(str, legal))
        gh("release", "edit", tag, "--repo", args.repo, "--draft=false", "--latest=false")
        return
    for path in legal:
        if path.name in existing["assets"]:
            current = gh("release", "download", tag, "--repo", args.repo, "--pattern", path.name, "--output", "-").stdout
            if current != path.read_text(encoding="utf-8"):
                fail(f"{path.name} on the Release differs from the new one; assets are never replaced")
        else:
            gh("release", "upload", tag, "--repo", args.repo, str(path))
    gh("release", "upload", tag, "--repo", args.repo, str(pack_asset))
    gh("release", "upload", tag, "--repo", args.repo, str(manifest_asset))


def verify(args, tag, files):
    data = json.loads(gh("api", f"repos/{args.repo}/releases/tags/{tag}").stdout)
    assets = {asset["name"]: asset for asset in data["assets"]}
    for path in files:
        asset = assets.get(path.name)
        body = path.read_bytes()
        if not asset or asset["size"] != len(body) or asset.get("digest") != "sha256:" + sha256(body):
            fail(f"{path.name}: Release asset does not match the uploaded file")
    if data["draft"] or data["prerelease"]:
        fail(f"{tag} is still a draft or a prerelease")
    print(f"published {tag}: " + ", ".join(f"{p.name} {p.stat().st_size} B" for p in files))
    print(data["html_url"])


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--pack-id", required=True)
    parser.add_argument("--publication", type=int, required=True)
    parser.add_argument("--pipeline-jar", type=Path, required=True)
    parser.add_argument("--target", help="commit the new tag points to (required when the Release is new)")
    parser.add_argument("--s3", default="http://127.0.0.1:9090")
    parser.add_argument("--bucket", default="doclens")
    parser.add_argument("--repo", default="KangWooJu/DocLens")
    parser.add_argument("--java", default="java")
    parser.add_argument("--work", type=Path, help="new folder for the downloaded and generated files")
    parser.add_argument("--accept-violations", action="store_true")
    parser.add_argument("--dry-run", action="store_true")
    args = parser.parse_args(argv)
    args.work = args.work or Path(tempfile.mkdtemp(prefix="pack-release-"))
    args.work.mkdir(parents=True, exist_ok=True)
    if any(args.work.iterdir()):
        fail(f"{args.work} is not empty")
    tag, n = f"pack-{args.pack_id}", args.publication

    manifest_bytes = s3_get(args.s3, args.bucket, manifest_key(args.pack_id, n))
    if manifest_bytes is None:
        fail(f"{manifest_key(args.pack_id, n)} not found in {args.bucket}")
    manifest = json.loads(manifest_bytes)
    if problems := manifest_problems(manifest, args.pack_id, n):
        fail("; ".join(problems))
    pack_asset = args.work / asset_name(manifest["objectKey"])
    manifest_asset = args.work / asset_name(manifest_key(args.pack_id, n))
    pack_bytes = s3_get(args.s3, args.bucket, manifest["objectKey"]) or b""
    if len(pack_bytes) != manifest["sizeBytes"] or "sha256:" + sha256(pack_bytes) != manifest["checksum"]:
        fail("the Pack does not match the manifest size and checksum")
    pack_asset.write_bytes(pack_bytes)
    if problems := pack_problems(dict(pack_rows(pack_asset, "SELECT key, value FROM pack_meta"))):
        fail("; ".join(problems))
    report_bytes = s3_get(args.s3, args.bucket, manifest["objectKey"] + ".legal-report.json")
    if report_bytes is None:
        fail("no legal report next to the Pack; the Build ran without C1")
    report = json.loads(report_bytes)
    if report.get("packChecksum") != manifest["checksum"] or report.get("buildId") != manifest["buildId"]:
        fail("the legal report belongs to another Build")
    manifest_asset.write_bytes(manifest_bytes)
    report_path = args.work / "legal-report.json"
    report_path.write_bytes(report_bytes)

    recheck(args, manifest, pack_asset, report_path, args.work)
    legal = legal_files(args, manifest, pack_asset, args.work)

    existing = release(args.repo, tag)
    if existing and existing["isDraft"]:
        fail(f"{tag} is a draft; publish or delete it by hand first")
    names = existing["assets"] if existing else []
    if n != next_publication(names):
        fail(f"publication {n} is not the next number {next_publication(names)} of {tag}")
    if pack_asset.name in names or manifest_asset.name in names:
        fail(f"{tag} already has {pack_asset.name} or {manifest_asset.name}; assets are never replaced")
    if existing is None and not args.target:
        fail("--target is required to create the Release")
    files = [pack_asset, manifest_asset, *legal]
    print(f"ready: {tag} " + ", ".join(f"{p.name} {p.stat().st_size} B sha256 {sha256(p.read_bytes())}" for p in files))
    if args.dry_run:
        print(f"dry run, nothing uploaded; files in {args.work}")
        return
    upload(args, tag, existing, pack_asset, manifest_asset, legal)
    verify(args, tag, files)


if __name__ == "__main__":
    main()
