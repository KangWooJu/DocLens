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
C2 release stage: python3 tools/third_party_notices.py runtime <source archive> <runtime tar>...
    Checks each jlink runtime archive and the Eclipse Temurin source archive against licenses/java-runtime.md
    (release workflow, blocking there).

Exit 1 when the report lists a problem; CI runs it report-only (continue-on-error).
Standard library only.
"""

import argparse
import hashlib
import io
import re
import sys
import tarfile
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
REPORT_TSV = ROOT / "mcp-server/build/reports/dependency-license/pom-licenses.tsv"
OVERRIDES_TSV = ROOT / "licenses/overrides.tsv"
JAVA_RUNTIME_MD = ROOT / "licenses/java-runtime.md"
GENERATED = ROOT / "mcp-server/build/third-party/THIRD_PARTY_NOTICES.md"
APACHE_TEXT = "LICENSE"
JAR_META_INF = ("META-INF/LICENSE", "META-INF/NOTICE", "META-INF/THIRD_PARTY_NOTICES.md")

# SPDX ids accepted without review. Several POM licenses mean a choice, so one allowed id is enough.
# EPL-2.0: logback and jakarta.annotation-api, dual-licensed, used unmodified.
ALLOWED = {"Apache-2.0", "MIT", "MIT-0", "BSD-2-Clause", "BSD-3-Clause", "EPL-2.0"}

# Allowed only for these file names, listed in the `files` column of a component row and present in its host jar.
# P7-3 (2026-12-10): the GCC Runtime Library Exception covers these runtime libraries combined with GCC-compiled code
# (the DJL tokenizers DLL), so the id stays out of ALLOWED, where any GPLv3 component would pass.
ALLOWED_FILES = {"GPL-3.0-or-later WITH GCC-exception-3.1": {"libgcc_s_seh-1.dll", "libstdc++-6.dll"}}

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


def jar_entries(jar_bytes):
    with zipfile.ZipFile(io.BytesIO(jar_bytes)) as jar:
        return set(jar.namelist())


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
    host_entries = {}
    for file_name in sorted(libs):
        matches = by_file.get(file_name, [])
        artifact = re.sub(r"-[0-9][^-]*(-[^-]+)?\.jar$", "", file_name)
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
        host_entries[coordinate] = jar_entries(libs[file_name])

    components = []
    jar_coordinates = {library["coordinate"] for library in libraries}
    for row in overrides:
        if row[0] != "component":
            continue
        _, host, name, spdx, url, paths, files = row
        if host != "-" and host not in jar_coordinates:
            continue
        used_rows.add(("component", host, name))
        if host == "-" and not any(entry.startswith("org/springframework/boot/loader/") for entry in entries):
            problems.append(("stale override", name, "no Spring Boot loader classes at the jar root"))
        label = f"{name} ({host})" if host != "-" else name
        digests = [license_text(path, label) for path in value(paths).split(",") if path]
        if spdx == "Apache-2.0":
            digests.append(license_text(APACHE_TEXT, label))
        listed = [path for path in value(files).split(",") if path]
        absent = [path for path in listed if path not in host_entries.get(host, entries)]
        if absent:
            problems.append(("stale override", label, f"not in the jar: {', '.join(absent)}"))
        allowed_names = ALLOWED_FILES.get(spdx, set())
        per_file = bool(listed) and not absent and all(path.rsplit("/", 1)[-1] in allowed_names for path in listed)
        if not allowed([spdx]) and not per_file:
            problems.append(("not in allow list", label, spdx))
        components.append({"name": name, "host": host, "spdx": spdx, "url": value(url), "texts": digests})

    # Every DLL in a host jar is listed in the files of that host's component rows, so a new DLL asks for a row
    for host in sorted({row[1] for row in overrides if row[0] == "component" and row[1] in host_entries}):
        dlls = {entry for entry in host_entries[host] if entry.lower().endswith(".dll")}
        listed = {
            path
            for row in overrides
            if row[0] == "component" and row[1] == host
            for path in value(row[6]).split(",")
            if path.lower().endswith(".dll")
        }
        if dlls != listed:
            detail = f"unlisted: {', '.join(sorted(dlls - listed)) or '-'}; listed but absent: {', '.join(sorted(listed - dlls)) or '-'}"
            problems.append(("dll list", host, detail))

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


def render(model, runtime=""):
    """THIRD_PARTY_NOTICES.md; runtime is licenses/java-runtime.md, appended unchanged as the last section."""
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
    return "\n".join(out) + "\n" + (f"\n{runtime}" if runtime else "")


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


RUNTIME_PLATFORMS = {"osx-aarch64", "linux-x64", "linux-aarch64"}
RUNTIME_TOP = {"bin", "conf", "legal", "lib", "release"}
RUNTIME_IMPLEMENTOR = "Eclipse Adoptium"
RUNTIME_ASSET = re.compile(r"^doclens-runtime-(.+)-(osx-aarch64|linux-x64|linux-aarch64)\.tar\.gz$")


def runtime_values(path):
    """{item: first code value} of the table rows in licenses/java-runtime.md."""
    return dict(re.findall(r"^\| ([^|`]+?) \| [^|`]*`([^`]+)`", path.read_text(encoding="utf-8"), re.M))


def sha256_file(path):
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        for block in iter(lambda: stream.read(1 << 20), b""):
            digest.update(block)
    return digest.hexdigest()


def runtime_image(tar_path):
    """Top-level names, members by path, release properties and sizes of one runtime archive."""
    with tarfile.open(tar_path) as archive:
        members = {}
        for member in archive.getmembers():
            name = member.name[2:] if member.name.startswith("./") else member.name
            if name and name != ".":
                members[name.rstrip("/")] = member
        release = {}
        if "release" in members and members["release"].isfile():
            text = archive.extractfile(members["release"]).read().decode("utf-8")
            release = dict(re.findall(r'^([A-Z_]+)="(.*)"$', text, re.M))
    return {
        "top": {name.split("/", 1)[0] for name in members},
        "members": members,
        "release": release,
        "bytes": sum(member.size for member in members.values() if member.isfile()),
    }


def runtime_report(values, source, tars):
    """C2 release stage: jlink runtime archives, their legal/ and release files, and the source archive."""
    problems = []
    build = values.get("Eclipse Temurin build", "")
    expected_source = f"OpenJDK21U-jdk-sources_{build.replace('+', '_')}.tar.gz"
    if not build or values.get("Source archive") != expected_source:
        problems.append(("java-runtime.md", "Source archive", f"expected `{expected_source}` for build `{build}`"))
    if source.name != expected_source:
        problems.append(("source archive", source.name, f"expected `{expected_source}`"))
    actual = sha256_file(source) if source.exists() else "missing"
    checksum_file = source.with_name(source.name + ".sha256.txt")
    published = checksum_file.read_text(encoding="utf-8").split() if checksum_file.exists() else []
    if published[:2] != [actual, source.name]:
        problems.append(("source archive", source.name, f"sha256 {actual} differs from {checksum_file.name}"))
    if actual != values.get("Source archive SHA-256"):
        problems.append(("source archive", source.name, f"sha256 {actual} differs from java-runtime.md"))
    if not source.with_name(source.name + ".sig").exists():
        problems.append(("source archive", source.name, "no .sig file next to it"))

    rows = []
    platforms = set()
    for tar_path in tars:
        match = RUNTIME_ASSET.match(tar_path.name)
        if not match:
            problems.append(("runtime archive", tar_path.name, "name is not doclens-runtime-<version>-<platform>.tar.gz"))
            continue
        platforms.add(match.group(2))
        image = runtime_image(tar_path)
        release = image["release"]
        modules = release.get("MODULES", "").split()
        if image["top"] != RUNTIME_TOP:
            problems.append(("layout (C4)", tar_path.name, f"top level is {', '.join(sorted(image['top']))}"))
        if "bin/java" not in image["members"]:
            problems.append(("layout (C4)", tar_path.name, "no bin/java"))
        missing = [module for module in modules if not image["members"].get(f"legal/{module}", tarfile.TarInfo()).isdir()]
        if not modules or missing:
            problems.append(("legal", tar_path.name, f"no legal/<module>/ for {', '.join(missing) or 'MODULES'}"))
        if not image["members"].get("legal/java.base/LICENSE", tarfile.TarInfo()).isfile():
            problems.append(("legal", tar_path.name, "no legal/java.base/LICENSE"))
        if release.get("IMPLEMENTOR") != RUNTIME_IMPLEMENTOR:
            problems.append(("release", tar_path.name, f"IMPLEMENTOR is {release.get('IMPLEMENTOR')!r}"))
        if release.get("JAVA_VERSION") != build.split("+")[0]:
            problems.append(("release", tar_path.name, f"JAVA_VERSION is {release.get('JAVA_VERSION')!r}, build `{build}`"))
        if not release.get("JAVA_RUNTIME_VERSION", "").startswith(f"{build}-"):
            problems.append(("release", tar_path.name, f"JAVA_RUNTIME_VERSION is {release.get('JAVA_RUNTIME_VERSION')!r}"))
        rows.append(
            f"| `{tar_path.name}` | {tar_path.stat().st_size:,} | {image['bytes']:,}"
            f" | {release.get('JAVA_RUNTIME_VERSION', '-')} | {len(modules)} | {' '.join(modules)} |"
        )
    if platforms != RUNTIME_PLATFORMS:
        problems.append(("runtime archive", "platforms", f"got {', '.join(sorted(platforms)) or 'none'}"))

    out = [
        "## Java runtime archives (C2 release stage)",
        "",
        f"- Eclipse Temurin build `{build}`, source archive `{source.name}` sha256 `{actual}`",
        "",
        "| Archive | Bytes (tar.gz) | Bytes (unpacked files) | JAVA_RUNTIME_VERSION | Modules | MODULES |",
        "| --- | --- | --- | --- | --- | --- |",
        *rows,
        "",
    ]
    if problems:
        out += ["| Problem | Item | Detail |", "| --- | --- | --- |"]
        out += [f"| {kind} | `{item}` | {detail} |" for kind, item, detail in problems]
    else:
        out.append("No problems.")
    return "\n".join(out) + "\n", problems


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
    if argv[:1] == ["runtime"]:
        text, problems = runtime_report(runtime_values(JAVA_RUNTIME_MD), Path(argv[1]), [Path(arg) for arg in argv[2:]])
        print(text, end="")
        return 1 if problems else 0
    parser = argparse.ArgumentParser()
    parser.add_argument("--jar", type=Path)
    parser.add_argument("--report", type=Path, default=REPORT_TSV)
    parser.add_argument("--overrides", type=Path, default=OVERRIDES_TSV)
    parser.add_argument("--out", type=Path, default=GENERATED)
    parser.add_argument("--committed", type=Path)
    args = parser.parse_args(argv)
    model = build(args.jar or default_jar(), pom_licenses(args.report), read_tsv(args.overrides), ROOT)
    generated = render(model, JAVA_RUNTIME_MD.read_text(encoding="utf-8"))
    args.out.parent.mkdir(parents=True, exist_ok=True)
    args.out.write_text(generated, encoding="utf-8")
    text, problems = report(model, args.committed, generated)
    print(text, end="")
    return 1 if problems else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
