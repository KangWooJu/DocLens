"""Third-party notices for the mcp-server bootJar (check C2) and a scan of any jar (check C2r).

Generate (the release PR commits the result at the repository root):
    ./gradlew :mcp-server:bootJar :mcp-server:generateLicenseReport
    python3 tools/third_party_notices.py --out THIRD_PARTY_NOTICES.md

C2 report: python3 tools/third_party_notices.py [--committed THIRD_PARTY_NOTICES.md]
    Writes the generated file under mcp-server/build/ and prints a Markdown report.
    --committed also compares the generated file with the committed one (release workflow only:
    a dependency update PR would always differ).
C2r: python3 tools/third_party_notices.py scan <jar>
    Bundled libraries of any bootJar and the license files each one carries.

Exit 1 when the report lists a problem; CI runs it report-only (continue-on-error).
Standard library only.
"""

import argparse
import hashlib
import io
import re
import sys
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
REPORT_TSV = ROOT / "mcp-server/build/reports/dependency-license/pom-licenses.tsv"
OVERRIDES_TSV = ROOT / "licenses/overrides.tsv"
GENERATED = ROOT / "mcp-server/build/third-party/THIRD_PARTY_NOTICES.md"
APACHE_TEXT = "LICENSE"
JAR_META_INF = ("META-INF/LICENSE", "META-INF/NOTICE", "META-INF/THIRD_PARTY_NOTICES.md")

# SPDX ids accepted without review. Several POM licenses mean a choice, so one allowed id is enough.
# EPL-2.0: logback and jakarta.annotation-api, dual-licensed, used unmodified.
ALLOWED = {"Apache-2.0", "MIT", "MIT-0", "BSD-2-Clause", "BSD-3-Clause", "EPL-2.0"}

LICENSE_FILE = re.compile(r"(?i)^(license|copying|notice|thirdpartynotices)([._-].*)?$")
NOTICE_FILE = re.compile(r"(?i)^(notice|thirdpartynotices)")


def license_files(jar_bytes):
    """(path, bytes) of LICENSE*, COPYING*, NOTICE* and ThirdPartyNotices* files in a jar, by path."""
    with zipfile.ZipFile(io.BytesIO(jar_bytes)) as jar:
        return sorted(
            (name, jar.read(name))
            for name in jar.namelist()
            if not name.endswith(("/", ".class")) and LICENSE_FILE.match(name.rsplit("/", 1)[-1])
        )


def bundled_jars(boot_jar):
    """{file name: bytes} of BOOT-INF/lib/*.jar, and the set of entries outside BOOT-INF/."""
    with zipfile.ZipFile(boot_jar) as jar:
        names = jar.namelist()
        libs = {
            name.rsplit("/", 1)[-1]: jar.read(name)
            for name in names
            if name.startswith("BOOT-INF/lib/") and name.endswith(".jar")
        }
        return libs, set(names)


def read_tsv(path):
    lines = path.read_text(encoding="utf-8").splitlines()
    return [line.split("\t") for line in lines if line.strip() and not line.startswith("#")]


def pom_licenses(path):
    """{group:name:version: [(spdx, url)]} from the Gradle License Report renderer output."""
    modules = {}
    for coordinate, version, spdx, url in read_tsv(path):
        licenses = modules.setdefault(f"{coordinate}:{version}", [])
        if spdx or url:
            licenses.append((spdx, url))
    return modules


def value(field):
    return "" if field == "-" else field


def allowed(spdx_ids):
    """True when one id is allowed; an id with AND needs every part allowed."""
    return any(all(part.strip() in ALLOWED for part in spdx.split(" AND ")) for spdx in spdx_ids if spdx)


def build(boot_jar, poms, overrides, root):
    """Libraries, components, texts and problems of one bootJar."""
    libs, entries = bundled_jars(boot_jar)
    by_file = {}
    for coordinate in poms:
        group_name, version = coordinate.rsplit(":", 1)
        by_file.setdefault(f"{group_name.split(':')[1]}-{version}.jar", []).append(coordinate)
    own = {row[1] for row in overrides if row[0] == "own"}
    library_rows = {row[1]: row for row in overrides if row[0] == "library"}
    texts = {}
    problems = []
    used_rows = set()

    def add_text(data, source, user):
        digest = hashlib.sha256(data).hexdigest()
        text = texts.setdefault(digest, {"data": data, "sources": []})
        text["sources"].append((user, source))
        return digest

    def license_text(path, user):
        return add_text((root / path).read_bytes(), f"`{path}`", user)

    libraries = []
    own_modules = []
    for file_name in sorted(libs):
        matches = by_file.get(file_name, [])
        artifact = re.sub(r"-[0-9][^-]*\.jar$", "", file_name)
        if not matches and artifact in own:
            own_modules.append(artifact)
            used_rows.add(("own", artifact))
            continue
        if len(matches) != 1:
            problems.append(("unknown library", file_name, "not in the license report" if not matches else ", ".join(matches)))
            continue
        coordinate = matches[0]
        licenses = list(poms[coordinate])
        row = library_rows.get(coordinate)
        if row:
            used_rows.add(("library", coordinate))
            if not licenses and value(row[3]):
                licenses = [(row[3], value(row[4]))]
        spdx_ids = [spdx for spdx, _ in licenses]
        digests = []
        has_license_text = False
        for path, data in license_files(libs[file_name]):
            digests.append(add_text(data, f"`{path}` in the jar", coordinate))
            has_license_text |= not NOTICE_FILE.match(path.rsplit("/", 1)[-1])
        for path in value(row[5]).split(",") if row else []:
            if path:
                digests.append(license_text(path, coordinate))
                has_license_text = True
        if "Apache-2.0" in spdx_ids:
            digests.append(license_text(APACHE_TEXT, coordinate))
            has_license_text = True
        if not spdx_ids:
            problems.append(("no license", coordinate, "no POM license and no override"))
        elif not allowed(spdx_ids):
            problems.append(("not in allow list", coordinate, " / ".join(spdx_ids)))
        if not has_license_text:
            problems.append(("no license text", coordinate, "no license file in the jar and no override text"))
        libraries.append({"coordinate": coordinate, "licenses": licenses, "texts": list(dict.fromkeys(digests))})

    components = []
    jar_coordinates = {library["coordinate"] for library in libraries}
    for row in overrides:
        if row[0] != "component":
            continue
        _, host, name, spdx, url, paths = row
        if host != "-" and host not in jar_coordinates:
            continue
        used_rows.add(("component", host, name))
        if host == "-" and not any(entry.startswith("org/springframework/boot/loader/") for entry in entries):
            problems.append(("stale override", name, "no Spring Boot loader classes at the jar root"))
        label = f"{name} ({host})" if host != "-" else name
        digests = [license_text(path, label) for path in value(paths).split(",") if path]
        if spdx == "Apache-2.0":
            digests.append(license_text(APACHE_TEXT, label))
        if not allowed([spdx]):
            problems.append(("not in allow list", label, spdx))
        components.append({"name": name, "host": host, "spdx": spdx, "url": value(url), "texts": digests})

    for row in overrides:
        key = (row[0], row[1], row[2]) if row[0] == "component" else (row[0], row[1])
        if key not in used_rows:
            problems.append(("stale override", row[1], "no bundled jar matches this row"))

    libraries.sort(key=lambda library: library["coordinate"])
    ids = {}
    for library in libraries:
        for digest in library["texts"]:
            ids.setdefault(digest, f"T{len(ids) + 1}")
    for component in components:
        for digest in component["texts"]:
            ids.setdefault(digest, f"T{len(ids) + 1}")
    missing = [entry for entry in JAR_META_INF if entry not in entries]
    return {
        "jar": boot_jar.name,
        "own": own_modules,
        "libraries": libraries,
        "components": components,
        "texts": texts,
        "ids": ids,
        "problems": problems,
        "meta_inf_missing": missing,
    }


def fence(text):
    longest = max((len(run) for run in re.findall(r"`+", text)), default=0)
    return "`" * max(3, longest + 1)


def links(model, digests):
    return ", ".join(f"[{model['ids'][digest]}](#{model['ids'][digest].lower()})" for digest in digests) or "-"


def render(model):
    out = [
        "# Third-party notices",
        "",
        "Generated by `tools/third_party_notices.py`; do not edit by hand.",
        "",
        "The DocLens `mcp-server` jar bundles the libraries below; each keeps its own license.",
        f"DocLens code (the `mcp-server` classes and the modules {', '.join(f'`{name}`' for name in model['own'])})"
        " is licensed under the Apache License 2.0; see [LICENSE](LICENSE) and [NOTICE](NOTICE).",
        "",
        "- License ids are SPDX ids from each library's POM `<licenses>`, parent POMs included, read by the Gradle"
        " License Report plugin. Several ids mean the library offers a choice.",
        "- Texts are the `LICENSE*`, `COPYING*`, `NOTICE*` and `ThirdPartyNotices*` files inside each jar, unchanged"
        " except that CRLF line ends become LF, and the texts in `licenses/overrides.tsv` for what a jar does not carry."
        " Every Apache-2.0 library also points to the Apache License 2.0 text. Each distinct text appears once.",
        "",
        f"## Libraries ({len(model['libraries'])})",
        "",
        "| Library | Version | License (SPDX) | License URL | Texts |",
        "| --- | --- | --- | --- | --- |",
    ]
    for library in model["libraries"]:
        group_name, version = library["coordinate"].rsplit(":", 1)
        spdx = " / ".join(spdx for spdx, _ in library["licenses"]) or "-"
        urls = " ".join(url for _, url in library["licenses"] if url) or "-"
        out.append(f"| `{group_name}` | {version} | {spdx} | {urls} | {links(model, library['texts'])} |")
    out += [
        "",
        "## Components inside bundled jars",
        "",
        "| Component | Inside | License (SPDX) | URL | Texts |",
        "| --- | --- | --- | --- | --- |",
    ]
    for component in model["components"]:
        host = f"`{component['host']}`" if component["host"] != "-" else "jar root"
        out.append(
            f"| {component['name']} | {host} | {component['spdx']} | {component['url'] or '-'}"
            f" | {links(model, component['texts'])} |"
        )
    out += ["", "## Texts"]
    for digest, text_id in model["ids"].items():
        text = model["texts"][digest]
        body = text["data"].decode("utf-8", errors="replace").replace("\r\n", "\n").rstrip("\n")
        sources = sorted({source for _, source in text["sources"]})
        out += [
            "",
            f"### {text_id}",
            "",
            f"SHA-256 `{digest}`, from {', '.join(sources)}.",
            "",
            fence(body),
            body,
            fence(body),
        ]
    return "\n".join(out) + "\n"


def report(model, committed, generated):
    problems = list(model["problems"])
    for entry in model["meta_inf_missing"]:
        problems.append(("missing in jar", entry, "bootJar must carry it"))
    if committed is None:
        comparison = "not compared (release workflow only)"
    elif committed.exists() and committed.read_text(encoding="utf-8") == generated:
        comparison = "same as the generated file"
    else:
        comparison = "differs from the generated file"
        problems.append(("stale committed file", str(committed.name), "regenerate with --out and commit"))
    size = sum(len(text["data"]) for text in model["texts"].values())
    out = [
        "## Third-party licenses (C2, report only)",
        "",
        f"- Jar `{model['jar']}`: {len(model['libraries'])} third-party libraries,"
        f" {len(model['own'])} DocLens modules, {len(model['components'])} components",
        f"- Distinct license and notice texts: {len(model['texts'])} ({size:,} bytes)",
        f"- `META-INF/` LICENSE, NOTICE, THIRD_PARTY_NOTICES.md: "
        f"{'all present' if not model['meta_inf_missing'] else 'missing ' + ', '.join(model['meta_inf_missing'])}",
        f"- Committed `THIRD_PARTY_NOTICES.md`: {comparison}",
        "",
    ]
    if problems:
        out += ["| Problem | Item | Detail |", "| --- | --- | --- |"]
        out += [f"| {kind} | `{item}` | {detail} |" for kind, item, detail in problems]
    else:
        out.append("No problems.")
    return "\n".join(out) + "\n", problems


def scan(jar_path):
    """C2r: each bundled library of a released jar and the license files it carries."""
    libs, entries = bundled_jars(jar_path)
    rows = [(name, [path for path, _ in license_files(data)]) for name, data in sorted(libs.items())]
    without = [name for name, files in rows if not files]
    present = [entry for entry in JAR_META_INF if entry in entries]
    out = [
        f"## Bundled libraries of `{jar_path.name}` (C2r)",
        "",
        f"- Bundled libraries: {len(rows)}; without any LICENSE, COPYING, NOTICE or ThirdPartyNotices file: {len(without)}",
        f"- Top-level `META-INF/` notices: {', '.join(present) if present else 'none'}",
        "",
        "| Library jar | License files |",
        "| --- | --- |",
    ]
    out += [f"| `{name}` | {', '.join(f'`{path}`' for path in files) or '**none**'} |" for name, files in rows]
    return "\n".join(out) + "\n", without


def default_jar():
    jars = [jar for jar in (ROOT / "mcp-server/build/libs").glob("mcp-server-*.jar") if not jar.name.endswith("-plain.jar")]
    if len(jars) != 1:
        raise SystemExit(f"expected one mcp-server bootJar, found {[jar.name for jar in jars]}; pass --jar")
    return jars[0]


def main(argv):
    if argv[:1] == ["scan"]:
        text, without = scan(Path(argv[1]))
        print(text, end="")
        return 1 if without else 0
    parser = argparse.ArgumentParser()
    parser.add_argument("--jar", type=Path)
    parser.add_argument("--report", type=Path, default=REPORT_TSV)
    parser.add_argument("--overrides", type=Path, default=OVERRIDES_TSV)
    parser.add_argument("--out", type=Path, default=GENERATED)
    parser.add_argument("--committed", type=Path)
    args = parser.parse_args(argv)
    model = build(args.jar or default_jar(), pom_licenses(args.report), read_tsv(args.overrides), ROOT)
    generated = render(model)
    args.out.parent.mkdir(parents=True, exist_ok=True)
    args.out.write_text(generated, encoding="utf-8")
    text, problems = report(model, args.committed, generated)
    print(text, end="")
    return 1 if problems else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
