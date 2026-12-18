"""Language-neutral contract checks for contracts/v1.

Checks schema validity, every example against its declared schema, that every
example file is listed in examples/index.json, and that the golden vectors are
internally consistent. Language implementations are tested against the same
files in their own test suites.

`check_contracts.py legal [changed paths...]` runs C3 instead: the pinned
upstream legal copies under pipeline/src/main/resources/legal/ (design 7).
"""

import hashlib
import json
import os
import re
import struct
import sys
import time
import unicodedata
import urllib.request
from datetime import datetime
from pathlib import Path

from jsonschema import Draft202012Validator, FormatChecker
from jsonschema.exceptions import ValidationError

CONTRACTS = Path(__file__).resolve().parents[1] / "contracts" / "v1"
EXAMPLES = CONTRACTS / "examples"

# Contract timestamps are UTC with a trailing Z and at most 9 fractional digits.
UTC_TIMESTAMP = re.compile(
    r"[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}(?:\.[0-9]{1,9})?Z"
)
FORMAT_CHECKER = FormatChecker()


@FORMAT_CHECKER.checks("date-time", raises=ValueError)
def is_utc_timestamp(value: object) -> bool:
    if not isinstance(value, str):
        return True

    if UTC_TIMESTAMP.fullmatch(value) is None:
        return False

    # Real calendar check on the seconds part (rejects 2026-02-29, hour 24).
    datetime.fromisoformat(value[:19] + "+00:00")
    return True


def load_json(path: Path) -> object:
    return json.loads(path.read_text(encoding="utf-8"))


def load_schemas() -> dict[str, dict]:
    schemas = {}

    for path in sorted(CONTRACTS.glob("*.schema.json")):
        schema = load_json(path)
        Draft202012Validator.check_schema(schema)
        schemas[path.name] = schema

    return schemas


def validator_for(
    schema: dict,
    definition: str | None,
) -> Draft202012Validator:
    if definition is None:
        return Draft202012Validator(
            schema,
            format_checker=FORMAT_CHECKER,
        )

    if definition not in schema["$defs"]:
        raise SystemExit(f"unknown definition: {definition}")

    target = {
        "$schema": schema["$schema"],
        "$defs": schema["$defs"],
        "$ref": f"#/$defs/{definition}",
    }
    return Draft202012Validator(
        target,
        format_checker=FORMAT_CHECKER,
    )


def check_examples(schemas: dict[str, dict]) -> int:
    entries = load_json(EXAMPLES / "index.json")["examples"]
    listed = [entry["file"] for entry in entries]

    if len(listed) != len(set(listed)):
        raise SystemExit("index.json lists a file more than once")

    present = {
        path.name
        for path in EXAMPLES.glob("*.json")
        if path.name != "index.json"
    }
    if present != set(listed):
        raise SystemExit(
            "index.json does not match example files: "
            f"unlisted={sorted(present - set(listed))} "
            f"missing={sorted(set(listed) - present)}"
        )

    for entry in entries:
        validator = validator_for(
            schemas[entry["schema"]],
            entry["definition"],
        )
        errors = list(validator.iter_errors(load_json(EXAMPLES / entry["file"])))

        if entry["expect"] == "accepted" and errors:
            raise SystemExit(f"{entry['file']} should pass: {errors[0].message}")

        if entry["expect"] == "rejected" and not errors:
            raise SystemExit(f"{entry['file']} should be rejected")

        if entry["expect"] not in ("accepted", "rejected"):
            raise SystemExit(f"{entry['file']}: unknown expect {entry['expect']}")

    return len(entries)


def nfc(value: object) -> object:
    if isinstance(value, str):
        return unicodedata.normalize("NFC", value)

    if isinstance(value, list):
        return [nfc(item) for item in value]

    if isinstance(value, dict):
        return {key: nfc(item) for key, item in value.items()}

    return value


def check_canonical_vectors() -> int:
    vectors = load_json(CONTRACTS / "canonical-golden-vectors.json")

    for vector in vectors:
        encoded = json.dumps(
            nfc(vector["input"]),
            sort_keys=True,
            ensure_ascii=False,
            separators=(",", ":"),
            allow_nan=False,
        ).encode("utf-8")

        if encoded.hex() != vector["canonicalUtf8Hex"]:
            raise SystemExit(f"canonical vector {vector['name']}: bytes differ")

        if "sha256:" + hashlib.sha256(encoded).hexdigest() != vector["hash"]:
            raise SystemExit(f"canonical vector {vector['name']}: hash differs")

    return len(vectors)


def check_id_vectors() -> int:
    vectors = load_json(CONTRACTS / "id-golden-vectors.json")

    for vector in vectors:
        encoded = b""

        for field in vector["fields"]:
            body = unicodedata.normalize("NFC", field).encode("utf-8")
            encoded += struct.pack(">I", len(body)) + body

        if encoded.hex() != vector["encodedHex"]:
            raise SystemExit(f"id vector {vector['name']}: encoding differs")

        if "sha256:" + hashlib.sha256(encoded).hexdigest() != vector["id"]:
            raise SystemExit(f"id vector {vector['name']}: id differs")

    return len(vectors)


URL_VECTOR_KEYS = {"name", "base", "href", "canonical", "javaTarget"}
# Canonical paths keep only these ASCII characters; percent escapes use uppercase hex.
CANONICAL_PATH = re.compile(r"(?:[A-Za-z0-9\-._~!$&'()*+,;=:@/]|%[0-9A-F]{2})*")


def check_url_vectors() -> int:
    document = load_json(CONTRACTS / "url-canonical-vectors.json")
    hosts = document["scope"]["allowedHosts"]
    prefixes = document["scope"]["allowedPathPrefixes"]
    vectors = document["vectors"]
    names = [vector["name"] for vector in vectors]

    if not hosts or not prefixes or len(names) != len(set(names)):
        raise SystemExit("url vectors need a scope and unique names")

    for vector in vectors:
        if set(vector) != URL_VECTOR_KEYS:
            raise SystemExit(f"url vector {vector.get('name')}: keys must be {sorted(URL_VECTOR_KEYS)}")

        canonical = vector["canonical"]

        if canonical is not None:
            match = re.fullmatch(r"https://([a-z0-9.-]+)(/.*)", canonical)

            if (
                match is None
                or match.group(1) not in hosts
                or not any(match.group(2).startswith(prefix) for prefix in prefixes)
                or CANONICAL_PATH.fullmatch(match.group(2)) is None
            ):
                raise SystemExit(f"url vector {vector['name']}: canonical is outside the scope or not normalized")

        if vector["javaTarget"] is not None and "#" in vector["javaTarget"]:
            raise SystemExit(f"url vector {vector['name']}: javaTarget keeps a fragment")

    return len(vectors)


REPO = Path(__file__).resolve().parents[1]
LEGAL_DIR = "pipeline/src/main/resources/legal/"
LEGAL = REPO / LEGAL_DIR
REGISTRY = REPO / "collector" / "registry"
LEGAL_SPDX = {"Apache-2.0"}
# source.json key of each pinned file and its local name
LEGAL_FILES = {"licenseFile": "LICENSE.txt", "noticeTemplate": "NOTICE.txt"}
SOURCE_KEYS = {"project", "exactVersion", "repository", "tag", "commit", "license", *LEGAL_FILES}
# Optional pinned excerpt: the documentation's "Copies of this document ..." paragraph (project plan 43.208 U-1)
COPY_TERMS = "COPY-TERMS.txt"
YEAR = re.compile(r"[0-9]{4}")
GITHUB = "https://github.com/"
COMMIT = re.compile(r"[0-9a-f]{40}")
SHA256 = re.compile(r"[0-9a-f]{64}")
# Collection policy: at least 2 s between requests to the same host
UPSTREAM_INTERVAL_SECONDS = 2


def sha256_hex(body: bytes) -> str:
    return hashlib.sha256(body).hexdigest()


def load_pinned(problems: list[str]) -> dict[str, dict]:
    pinned = {}

    for path in sorted(LEGAL.glob("*/source.json")):
        name = path.parent.name

        try:
            source = load_json(path)
        except ValueError as error:
            problems.append(f"{name}/source.json: not JSON ({error})")
            continue

        missing = SOURCE_KEYS - set(source)
        if missing:
            problems.append(f"{name}/source.json: missing {sorted(missing)}")
            continue

        if name != f"{source['project']}-{source['exactVersion']}":
            problems.append(f"{name}: directory must be <project>-<exactVersion> from source.json")

        if not source["repository"].startswith(GITHUB) or COMMIT.fullmatch(source["commit"]) is None:
            problems.append(f"{name}/source.json: repository must be {GITHUB}<owner>/<repo> and commit 40 hex")
            continue

        if source["license"] not in LEGAL_SPDX:
            problems.append(f"{name}/source.json: license {source['license']} is not in {sorted(LEGAL_SPDX)}")

        for key, file_name in LEGAL_FILES.items():
            entry = source[key]
            local = path.parent / file_name

            if not isinstance(entry, dict) or not entry.get("path") or SHA256.fullmatch(str(entry.get("sha256"))) is None:
                problems.append(f"{name}/source.json: {key} needs path and a 64 hex sha256")
            elif not local.is_file():
                problems.append(f"{name}/{file_name}: missing")
            elif sha256_hex(local.read_bytes()) != entry["sha256"]:
                problems.append(f"{name}/{file_name}: sha256 differs from source.json")

        # ${copyright} is the upstream build year; DocLens pins the tag's GitHub release year (43.208 U-2)
        notice = path.parent / "NOTICE.txt"
        year = source.get("copyrightYear")
        if year is not None and YEAR.fullmatch(str(year)) is None:
            problems.append(f"{name}/source.json: copyrightYear must be 4 digits")
        elif year is None and notice.is_file() and b"${copyright}" in notice.read_bytes():
            problems.append(f"{name}/source.json: NOTICE.txt has ${{copyright}} but copyrightYear is missing")

        terms = source.get("documentCopyTerms")
        local_terms = path.parent / COPY_TERMS
        if terms is not None:
            if not isinstance(terms, dict) or not terms.get("path") or SHA256.fullmatch(str(terms.get("sha256"))) is None:
                problems.append(f"{name}/source.json: documentCopyTerms needs path and a 64 hex sha256")
            elif not local_terms.is_file() or not local_terms.read_bytes().strip():
                problems.append(f"{name}/{COPY_TERMS}: missing or empty")
        elif local_terms.is_file():
            problems.append(f"{name}/{COPY_TERMS}: present but source.json has no documentCopyTerms")

        pinned[name] = source

    return pinned


def check_registry_coverage(
    pinned: dict[str, dict],
    problems: list[str],
) -> None:
    for registry in sorted(REGISTRY.glob("*.json")):
        for entry in load_json(registry)["sources"]:
            name = f"{entry['project']}-{entry['exactVersion']}"
            source = pinned.get(name)

            if source is None:
                problems.append(f"{registry.name} {entry['sourceId']}: no pinned legal copy {LEGAL_DIR}{name}/")
                continue

            # Registry URLs pin the commit as /<owner>/<repo>/<commit>/...
            expected = f"/{source['repository'].removeprefix(GITHUB)}/{source['commit']}/"
            stray = [
                prefix
                for prefix in entry["allowedPathPrefixes"]
                if not prefix.startswith(expected)
            ]
            if stray:
                problems.append(f"{registry.name} {entry['sourceId']}: {len(stray)} path prefixes are not under {expected}")


def check_upstream(
    pinned: dict[str, dict],
    changed: list[str],
    problems: list[str],
) -> list[str]:
    names = sorted(
        {
            path.removeprefix(LEGAL_DIR).split("/")[0]
            for path in changed
            if path.startswith(LEGAL_DIR)
        }
    )
    compared = []
    requests = 0

    for name in names:
        # A removed directory, or a source.json already reported as broken
        source = pinned.get(name)
        if source is None or not all(isinstance(source[key], dict) and source[key].get("path") for key in LEGAL_FILES):
            continue

        for key, file_name in LEGAL_FILES.items():
            url = (
                "https://raw.githubusercontent.com/"
                f"{source['repository'].removeprefix(GITHUB)}/{source['commit']}/{source[key]['path']}"
            )
            if requests:
                time.sleep(UPSTREAM_INTERVAL_SECONDS)
            requests += 1

            try:
                with urllib.request.urlopen(url, timeout=30) as response:
                    upstream = sha256_hex(response.read())
            except OSError as error:
                problems.append(f"{name}/{file_name}: upstream fetch failed: {url} ({error})")
                continue

            local_path = LEGAL / name / file_name
            local = sha256_hex(local_path.read_bytes()) if local_path.is_file() else "missing"
            compared.append(f"{name}/{file_name} {url} sha256 {upstream}")

            if upstream != local:
                problems.append(f"{name}/{file_name}: local {local} differs from upstream {upstream} at {url}")

        terms = source.get("documentCopyTerms")
        local_terms = LEGAL / name / COPY_TERMS
        if not isinstance(terms, dict) or not terms.get("path") or not local_terms.is_file():
            continue

        url = (
            "https://raw.githubusercontent.com/"
            f"{source['repository'].removeprefix(GITHUB)}/{source['commit']}/{terms['path']}"
        )
        time.sleep(UPSTREAM_INTERVAL_SECONDS)
        requests += 1

        try:
            with urllib.request.urlopen(url, timeout=30) as response:
                body = response.read()
        except OSError as error:
            problems.append(f"{name}/{COPY_TERMS}: upstream fetch failed: {url} ({error})")
            continue

        compared.append(f"{name}/{COPY_TERMS} {url} sha256 {sha256_hex(body)}")

        # The pinned text is an excerpt, so the upstream file pins the sha256 and must contain the text unchanged
        if sha256_hex(body) != terms["sha256"]:
            problems.append(f"{name}/{COPY_TERMS}: upstream {terms['path']} sha256 differs from source.json")
        if local_terms.read_bytes() not in body:
            problems.append(f"{name}/{COPY_TERMS}: text is not in upstream {terms['path']}")

    return compared


def check_legal_copies(changed: list[str]) -> None:
    """C3: pinned upstream legal copies; the upstream comparison runs for changed copies only."""
    problems = []
    pinned = load_pinned(problems)
    check_registry_coverage(pinned, problems)
    compared = check_upstream(pinned, changed, problems)

    lines = [
        "### C3 pinned legal copies",
        "",
        f"- Pinned copies: {', '.join(sorted(pinned)) or 'none'}",
        f"- Upstream comparisons: {len(compared)}" + ("" if compared else " (no change under legal/)"),
        *[f"  - `{line}`" for line in compared],
        f"- Violations: {len(problems)}",
        *[f"  - {problem}" for problem in problems],
    ]
    report = "\n".join(lines) + "\n"
    print(report)

    summary = os.environ.get("GITHUB_STEP_SUMMARY")
    if summary:
        with open(summary, "a", encoding="utf-8") as handle:
            handle.write(report)

    if problems:
        sys.exit(f"legal copies: {len(problems)} violations")


def main() -> None:
    if sys.argv[1:2] == ["legal"]:
        check_legal_copies(sys.argv[2:])
        return

    schemas = load_schemas()
    examples = check_examples(schemas)
    canonical = check_canonical_vectors()
    ids = check_id_vectors()
    urls = check_url_vectors()

    print(
        f"contracts ok: {len(schemas)} schemas, {examples} examples, "
        f"{canonical} canonical vectors, {ids} id vectors, {urls} url vectors"
    )


if __name__ == "__main__":
    try:
        main()
    except ValidationError as error:
        sys.exit(f"invalid schema: {error.message}")
