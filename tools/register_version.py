#!/usr/bin/env python3
"""Find new Spring Boot and Spring Framework releases and write the files that register one version.

    python3 tools/register_version.py check
    python3 tools/register_version.py add spring-boot 4.2.2

check prints JSON: versions to register, new version lines, new tags without a rule, lines whose support has ended.
add writes, from the commit behind the release tag:
  collector/registry/<project>-<version>.json            pages and includes, one path each
  pipeline/src/main/resources/legal/<project>-<version>/  LICENSE, NOTICE and copy terms byte for byte, source.json
  NOTICE and plugin/NOTICE                               the version's header line and text
and prints a Markdown summary for the pull request. It stops before writing anything when the source does not look as
expected, and never overwrites a registered version. If writing itself fails, undo the files that git status shows.

It covers the Antora layout: Spring Boot 3.5 and later, Spring Framework 6.2 and later. It does not check that the
parser converts every page. Upstream text is stored, never run. Needs the gh CLI, logged in.
"""

import argparse
import base64
import datetime
import hashlib
import json
import re
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
REGISTRY = "collector/registry"
LEGAL = "pipeline/src/main/resources/legal"
NAMES = {"spring-boot": "Spring Boot", "spring-framework": "Spring Framework"}

# Last day of commercial support per line, read by hand on SUPPORT_CHECKED from the support pages of spring.io, whose
# terms do not allow automated reading. A registered line needs an entry here (test_register_version.py).
SUPPORT_CHECKED = "2026-12-17"
SUPPORT_ENDS = {
    ("spring-boot", "4.2"): "2028-12-31",
    ("spring-boot", "4.1"): "2028-07-31",
    ("spring-boot", "4.0"): "2027-12-31",
    ("spring-boot", "3.5"): "2032-06-30",
    ("spring-boot", "2.7"): "2029-06-30",
    ("spring-framework", "7.1"): "2028-12-31",
    ("spring-framework", "7.0"): "2028-07-31",
    ("spring-framework", "6.2"): "2032-06-30",
    ("spring-framework", "5.3"): "2029-06-30",
}

# Registered by hand from an older source layout
NO_RULE = {("spring-boot", "2.7"), ("spring-framework", "5.3")}

BOOT_DOCS = ("documentation/spring-boot-docs/", "spring-boot-project/spring-boot-docs/")
FRAMEWORK_DOCS = "framework-docs/"
FRAMEWORK_INDEX = FRAMEWORK_DOCS + "modules/ROOT/pages/index.adoc"

# Pages the parser cannot convert yet, see docs/legal/SOURCES_AND_COLLECTION_POLICY.md
FRAMEWORK_HELD = {
    "core/appendix.adoc",
    "languages.adoc",
    "testing/appendix.adoc",
    "page-layout.adoc",
    "core/aop/ataspectj/pointcuts.adoc",
    "core/validation/beanvalidation.adoc",
    "testing/annotations/integration-spring/annotation-dirtiescontext.adoc",
}

# First match wins: the fixed NOTICE at the top of the repository, then the templates of older tags
NOTICES = {
    "spring-boot": (
        "NOTICE",
        "buildSrc/src/main/resources/org/springframework/boot/build/legal/NOTICE.txt",
        "buildSrc/src/main/resources/NOTICE.txt",
    ),
    "spring-framework": ("NOTICE", "framework-docs/src/docs/dist/notice.txt"),
}

HEADER = r"Spring \w+ \S+ \(tag \S+, commit \w{40}\):\n"


class Stop(Exception):
    """The source is not as expected, a person has to look."""


class GitHubError(Exception):
    """GitHub did not answer, try again later."""


def key(version):
    return tuple(int(part) for part in version.split("."))


def line(version):
    return version.rsplit(".", 1)[0]


# ---- check


def released():
    """{project: [release of the GitHub API]} of all releases."""
    return {
        project: [
            release
            for page in gh(f"repos/spring-projects/{project}/releases?per_page=100", "--paginate", "--slurp")
            for release in page
        ]
        for project in NAMES
    }


def registered(root):
    """{project: [version]} of the committed registry files."""
    found = {project: [] for project in NAMES}
    for path in (root / REGISTRY).glob("*.json"):
        project, version = re.fullmatch(r"(spring-[a-z]+)-(\d+\.\d+\.\d+)\.json", path.name).groups()
        found[project].append(version)
    return found


def classify(releases, versions, today):
    """What to do about each release; releases is {project: [release of the GitHub API]}."""
    result = {"register": [], "newLines": [], "withoutRule": [], "supportEnded": []}
    for project, known in versions.items():
        highest = {}
        for version in known:
            highest[line(version)] = max(highest.get(line(version), (0,)), key(version))
        newest_line = max(key(item) for item in highest)
        new_lines = {}
        for release in releases[project]:
            tag = re.fullmatch(r"v(\d+\.\d+\.\d+)", release["tag_name"])
            if release["draft"] or release["prerelease"] or not tag:
                continue
            version = tag.group(1)
            if line(version) in highest:
                if key(version) > highest[line(version)]:
                    kind = "withoutRule" if (project, line(version)) in NO_RULE else "register"
                    result[kind].append({"project": project, "version": version})
            elif key(line(version)) > newest_line:
                new_lines[line(version)] = max(new_lines.get(line(version), "0.0.0"), version, key=key)
        result["newLines"] += [
            {"project": project, "line": item, "version": version} for item, version in new_lines.items()
        ]
        result["supportEnded"] += [
            {"project": project, "line": item, "ended": SUPPORT_ENDS[project, item]}
            for item in highest
            if SUPPORT_ENDS[project, item] < today
        ]
    for kind in ("register", "withoutRule", "newLines"):
        result[kind].sort(key=lambda item: (item["project"], key(item["version"])), reverse=True)
    return result


# ---- GitHub


def gh(*args):
    result = subprocess.run(["gh", "api", *args], capture_output=True, text=True)
    if result.returncode:
        raise GitHubError(f"gh api {args[0]} failed: {result.stderr.strip()[-300:]}")
    return json.loads(result.stdout)


class Upstream:
    """Files of one release at the commit behind its tag."""

    def __init__(self, project, version):
        self.project, self.version = project, version
        self.repository = f"repos/spring-projects/{project}"
        self.commit = gh(f"{self.repository}/commits/v{version}")["sha"]
        if not re.fullmatch(r"[0-9a-f]{40}", self.commit):
            raise Stop(f"v{version} does not resolve to a commit")
        tree = gh(f"{self.repository}/git/trees/{self.commit}?recursive=1")
        if tree["truncated"]:
            raise Stop("the file list is truncated")
        self.blobs = {item["path"]: item["sha"] for item in tree["tree"] if item["type"] == "blob"}

    def released(self):
        return gh(f"{self.repository}/releases/tags/v{self.version}")["published_at"]

    def read(self, path):
        if path not in self.blobs:
            raise Stop(f"no {path} in the source")
        data = base64.b64decode(gh(f"{self.repository}/contents/{path}?ref={self.commit}")["content"])
        if hashlib.sha1(b"blob %d\0" % len(data) + data).hexdigest() != self.blobs[path]:
            raise Stop(f"{path} was not read completely")
        return data

    def texts(self, paths):
        for start in range(0, len(paths), 60):
            part = paths[start : start + 60]
            fields = " ".join(
                f"f{index}: object(expression: {json.dumps(self.commit + ':' + path)})"
                " { ... on Blob { text isTruncated } }"
                for index, path in enumerate(part)
            )
            query = f'query {{ repository(owner: "spring-projects", name: "{self.project}") {{ {fields} }} }}'
            blobs = gh("graphql", "-f", "query=" + query)["data"]["repository"]
            for index, path in enumerate(part):
                blob = blobs[f"f{index}"]
                if not blob or blob["text"] is None or blob["isTruncated"]:
                    raise Stop(f"{path} was not read completely")
                yield blob["text"]


# ---- registry file


def sources(upstream):
    """(pages, includes) of the reference documentation, as paths in the repository."""
    blobs = sorted(upstream.blobs)
    if upstream.project == "spring-boot":
        docs = next((docs for docs in BOOT_DOCS if any(path.startswith(docs) for path in blobs)), None)
        if docs is None:
            raise Stop("no documentation folder")
        modules = docs + "src/docs/antora/modules/"
        pages = [path for path in blobs if path.startswith(modules + "reference/pages/") and path.endswith(".adoc")]
        read = set()
        for text in upstream.texts(pages):
            for module, family, name in re.findall(r"include::(?:([\w-]+):)?(partial|example)\$([^\[]+)\[", text):
                path = f"{modules}{module or 'reference'}/{family}s/{name}"
                if path in upstream.blobs:
                    read.add(path)
        includes = [path for path in blobs if path.startswith(docs + "src/main/")] + sorted(read)
    else:
        docs = FRAMEWORK_DOCS
        root = docs + "modules/ROOT/"
        pages = [
            path
            for path in blobs
            if path.startswith(root + "pages/")
            and path.endswith(".adoc")
            and path.removeprefix(root + "pages/") not in FRAMEWORK_HELD
        ]
        includes = [path for path in blobs if path.startswith((root + "partials/", docs + "src/main/"))]
    if not pages or not includes:
        raise Stop(f"{len(pages)} pages and {len(includes)} includes below {docs}")
    for path in pages + includes:
        if not re.fullmatch(r"[A-Za-z0-9._/@+$-]+", path) or ".." in path.split("/"):
            raise Stop(f"unexpected characters in the path {path!r}")
    return pages, includes


def render(value, depth=0):
    """JSON as in the committed registry files: lists of up to one plain value stay on one line."""
    pad = "  " * depth
    if isinstance(value, dict):
        rows = (f"{pad}  {json.dumps(name)}: {render(item, depth + 1)}" for name, item in value.items())
        return "{\n" + ",\n".join(rows) + f"\n{pad}}}"
    if isinstance(value, list) and (len(value) > 1 or any(isinstance(item, dict) for item in value)):
        return "[\n" + ",\n".join(f"{pad}  {render(item, depth + 1)}" for item in value) + f"\n{pad}]"
    return json.dumps(value)


def registry(upstream, pages, includes):
    project, version = upstream.project, upstream.version
    root = f"/spring-projects/{project}/{upstream.commit}/"
    raw = "https://raw.githubusercontent.com" + root
    kind = project.removeprefix("spring-")

    def source(suffix, document_type, paths, discovery, selector):
        return {
            "sourceId": f"{project}-{version}-reference{suffix}",
            "project": project,
            "exactVersion": version,
            "sourceType": "git-blob",
            "documentType": document_type,
            "required": True,
            "applicability": "EXACT_RELEASE",
            "entryUrl": raw + "gradle.properties",
            "canonicalRoot": raw,
            "allowedHosts": ["raw.githubusercontent.com"],
            "allowedPathPrefixes": [root + path for path in ["gradle.properties", *paths]],
            "allowedQueryKeys": [],
            "redirectHosts": [],
            "excludePathPrefixes": [],
            "discoveryRuleId": discovery,
            "bodySelectorRuleId": selector,
            "versionRuleId": "gradle-properties-version-v1",
            "officialLinkEvidence": f"https://github.com/spring-projects/{project}/releases/tag/v{version}",
        }

    return (
        render(
            {
                "registryVersion": 1,
                "sources": [
                    source("", "REFERENCE", pages, "git-path-list-v1", f"{kind}-asciidoc-reference-v1"),
                    source(
                        "-includes", "EXAMPLE", includes, "git-path-list-with-entry-v1", f"{kind}-asciidoc-include-v1"
                    ),
                ],
            }
        )
        + "\n"
    )


# ---- pinned legal copies


def pinned(root):
    """{directory name: source.json} of the committed legal copies."""
    return {
        path.parent.name: json.loads(path.read_text(encoding="utf-8"))
        for path in sorted((root / LEGAL).glob("*/source.json"))
    }


def legal(upstream, known):
    """{file name: bytes} of the pinned copies, source.json included; known are the source.json values so far."""
    project, version = upstream.project, upstream.version

    def entry(path, data):
        return {"path": path, "sha256": hashlib.sha256(data).hexdigest()}

    def first(paths):
        path = next((path for path in paths if path in upstream.blobs), None)
        if path is None:
            raise Stop(f"none of {', '.join(paths)} in the source")
        return path, upstream.read(path)

    license_path, license_text = first(("LICENSE", "LICENSE.txt"))
    notice_path, notice_text = first(NOTICES[project])
    source = {
        "project": project,
        "exactVersion": version,
        "repository": f"https://github.com/spring-projects/{project}",
        "tag": f"v{version}",
        "commit": upstream.commit,
        "license": "Apache-2.0",
        "licenseFile": entry(license_path, license_text),
        "noticeTemplate": entry(notice_path, notice_text),
    }
    if source["licenseFile"]["sha256"] not in {item["licenseFile"]["sha256"] for item in known.values()}:
        raise Stop(f"{license_path} differs from every pinned LICENSE")
    files = {"LICENSE.txt": license_text, "NOTICE.txt": notice_text}

    if b"${copyright}" in notice_text:
        source["copyrightYear"] = upstream.released()[:4]
    if project == "spring-framework":
        if FRAMEWORK_INDEX not in upstream.blobs:
            raise Stop(f"no {FRAMEWORK_INDEX}")
        index = upstream.read(FRAMEWORK_INDEX)
        terms = re.search(rb"^Copies of this document.*?(?=\n\s*\n|\Z)", index, re.S | re.M)
        if not terms:
            raise Stop(f"no copy terms in {FRAMEWORK_INDEX}")
        files["COPY-TERMS.txt"] = terms.group().rstrip(b"\n") + b"\n"
        source["documentCopyTerms"] = entry(FRAMEWORK_INDEX, index)

    files["source.json"] = (json.dumps(source, indent=2) + "\n").encode()
    return files


# ---- NOTICE


def notice_header(source):
    return (
        f"{NAMES[source['project']]} {source['exactVersion']} (tag {source['tag']}, commit {source['commit']}):\n"
    )


def notice_body(source, template):
    """The NOTICE text of one version, filled in as the Spring build does."""
    text = (
        template.replace("${version}", source["exactVersion"])
        .replace("${license}", "Apache License, Version 2.0")
        .replace("${copyright}", source.get("copyrightYear", "${copyright}"))
    )
    if "${" in text:
        raise Stop("unknown placeholder in NOTICE")
    return text.rstrip("\n") + "\n"


def add_notice(notice, source, template, known, terms=None):
    """The NOTICE file with one more version, newest first; versions with the same fixed NOTICE share one copy."""
    project, name, version = source["project"], NAMES[source["project"]], key(source["exactVersion"])
    header, body = notice_header(source), notice_body(source, template)
    if header in notice:
        raise Stop("NOTICE already has this version")
    if terms is not None and terms not in notice:
        raise Stop("the copy terms differ from every text in NOTICE")

    # Blocks of this project as (start, versions): rendered texts name their version, a fixed text does not
    fixed = []
    rendered = []
    for block in re.finditer(rf"(?m)^(?:{HEADER})+", notice):
        headers = block.group().splitlines(True)
        if not headers[0].startswith(name + " "):
            continue
        versions = [key(item.removeprefix(name + " ").split(" ", 1)[0]) for item in headers]
        newest = ".".join(map(str, versions[0]))
        if notice.startswith(f"\n{name} {newest}\n", block.end()):
            rendered.append((block.start(), versions))
            continue
        fixed.append((block.start(), versions))
        if known.get(f"{project}-{newest}", {}).get("noticeTemplate") == source["noticeTemplate"]:
            newer = sum(len(item) for item, other in zip(headers, versions) if other > version)
            return notice[: block.start() + newer] + header + notice[block.start() + newer :]

    if body.startswith(f"{name} {source['exactVersion']}\n"):
        place = next((start for start, versions in rendered if versions[0] < version), None)
    else:
        # A fixed text can cover several lines: above the one with an older patch of this line, else above all
        above = (start for start, versions in fixed if any(o[:2] == version[:2] and o < version for o in versions))
        place = next(above, fixed[0][0] if fixed else None)
    if place is None:
        raise Stop("no place for this version in NOTICE")
    return notice[:place] + header + "\n" + body + "\n" + notice[place:]


# ---- add


def previous(root, project, version):
    """The highest registered patch below this one on the same line, or None."""
    lower = [
        item for item in registered(root)[project] if line(item) == line(version) and key(item) < key(version)
    ]
    return max(lower, key=key, default=None)


def collected(root, project, version):
    """[pages, includes] of a committed registry file, as sets of paths in the repository."""
    content = json.loads((root / REGISTRY / f"{project}-{version}.json").read_text(encoding="utf-8"))
    return [
        {path.split("/", 4)[4] for path in source["allowedPathPrefixes"]} - {"gradle.properties"}
        for source in content["sources"]
    ]


def summary(root, upstream, pages, includes, source, known):
    project, version = upstream.project, upstream.version
    url = f"https://github.com/spring-projects/{project}"
    lines = [
        f"### {NAMES[project]} {version}",
        "",
        f"- Tag [v{version}]({url}/releases/tag/v{version}), commit [{upstream.commit}]({url}/commit/{upstream.commit})",
        f"- {len(pages)} pages, {len(includes)} includes",
    ]
    before = previous(root, project, version)
    if before is None:
        return "\n".join([*lines, "- No lower patch of this line is registered to compare with"])
    for name, now, then in zip(("Pages", "Includes"), (set(pages), set(includes)), collected(root, project, before)):
        changes = [f"added `{path}`" for path in sorted(now - then)] + [
            f"removed `{path}`" for path in sorted(then - now)
        ]
        more = f" and {len(changes) - 20} more" if len(changes) > 20 else ""
        lines.append(f"- {name} against {before}: {', '.join(changes[:20]) + more if changes else 'same list'}")
    same = source["noticeTemplate"] == known[f"{project}-{before}"]["noticeTemplate"]
    lines.append(f"- NOTICE file: {'same as' if same else '**differs from**'} {before}")
    return "\n".join(lines)


def add(root, project, version):
    """Write the files of one version, return the Markdown summary."""
    if (project, line(version)) not in SUPPORT_ENDS or (project, line(version)) in NO_RULE:
        raise Stop(f"no rule for {project} {line(version)}")
    known = pinned(root)
    target = root / REGISTRY / f"{project}-{version}.json"
    copies = root / LEGAL / f"{project}-{version}"
    if target.exists() or copies.exists():
        raise Stop(f"{project} {version} is already registered")

    upstream = Upstream(project, version)
    properties = upstream.read("gradle.properties").decode()
    if re.findall(r"(?m)^version=(.*)$", properties) != [version]:
        raise Stop(f"gradle.properties at v{version} does not say version={version}")
    pages, includes = sources(upstream)
    files = legal(upstream, known)
    source = json.loads(files["source.json"])
    terms = files["COPY-TERMS.txt"].decode() if "COPY-TERMS.txt" in files else None
    notice = add_notice((root / "NOTICE").read_text(encoding="utf-8"), source, files["NOTICE.txt"].decode(), known, terms)
    report = summary(root, upstream, pages, includes, source, known)

    target.write_text(registry(upstream, pages, includes), encoding="utf-8")
    copies.mkdir()
    for name, data in files.items():
        (copies / name).write_bytes(data)
    for path in ("NOTICE", "plugin/NOTICE"):
        (root / path).write_text(notice, encoding="utf-8")
    return report


def version_argument(text):
    if not re.fullmatch(r"\d+\.\d+\.\d+", text):
        raise argparse.ArgumentTypeError("a version like 4.2.2")
    return text


def main():
    parser = argparse.ArgumentParser(description="Find and register new Spring versions")
    commands = parser.add_subparsers(dest="command", required=True)
    commands.add_parser("check", help="list what is new, as JSON")
    adding = commands.add_parser("add", help="write the files of one version")
    adding.add_argument("project", choices=sorted(NAMES))
    adding.add_argument("version", type=version_argument)
    args = parser.parse_args()
    try:
        if args.command == "add":
            print(add(ROOT, args.project, args.version))
        else:
            found = classify(released(), registered(ROOT), datetime.date.today().isoformat())
            print(json.dumps({**found, "supportChecked": SUPPORT_CHECKED}, indent=2))
    except (Stop, GitHubError) as stop:
        sys.exit(f"stopped: {stop}")


if __name__ == "__main__":
    main()
