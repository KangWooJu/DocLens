"""registry import, probe, approve, revoke 명령"""

import hashlib
import json
from collections.abc import Callable, Mapping
from dataclasses import replace
from pathlib import Path

import psycopg
import pytest

from collector.app import App
from collector.config import Settings
from collector.crawl.transport_gate import RawResponse
from collector.store.object_store import ObjectStore
from tests.conftest import (
    FAKE_COMMIT,
    ROOT,
    approve_sources,
    connected_app,
    definition,
    git_definition,
    record_probe,
    registry_file,
)
from tests.support.cli import cli
from tests.support.fixture_server import Reply, serving
from tests.support.fixture_site import site
from tests.support.loopback_connector import LoopbackConnector

SOURCE_ID = "spring-boot-4.1.3-reference"


def probe_state(pg: psycopg.Connection) -> tuple[str, str]:
    return (
        pg
        .execute(
            "SELECT probe_state, approval_state FROM collector.sources WHERE source_id = %s",
            (SOURCE_ID,),
        )
        .fetchone()
    )


def test_import_approve_revoke(
    app: App,
    settings: Settings,
    pg: psycopg.Connection,
    tmp_path: Path,
    capsys: pytest.CaptureFixture[str],
) -> None:
    code, out, _ = cli(
        app,
        capsys,
        "registry",
        "import",
        registry_file(tmp_path, definition()),
    )

    assert code == 0
    assert out[0]["approvalState"] == "BLOCKED"
    assert out[0]["definitionHash"].startswith("sha256:")

    code, _, err = cli(
        app,
        capsys,
        "registry",
        "approve",
        SOURCE_ID,
        "--by",
        "tester",
        "--parser-profile",
        "spring-antora-reference@2",
    )
    assert (code, err[0]["code"]) == (3, "VERSION_UNVERIFIED")

    record_probe(
        settings,
        SOURCE_ID,
        "4.1.3",
    )
    assert probe_state(pg) == ("PASSED", "BLOCKED")

    changed = {**definition(), "versionRuleId": "antora-meta-version-v2"}
    assert cli(
        app,
        capsys,
        "registry",
        "import",
        registry_file(tmp_path, changed),
    )[0] == 0
    assert probe_state(pg) == ("NONE", "BLOCKED")

    record_probe(
        settings,
        SOURCE_ID,
        "4.1.3",
    )
    code, out, _ = cli(
        app,
        capsys,
        "registry",
        "approve",
        SOURCE_ID,
        "--by",
        "tester",
        "--parser-profile",
        "spring-antora-reference@2",
    )
    assert (code, out[0]["approvalState"]) == (0, "APPROVED")

    assert cli(
        app,
        capsys,
        "registry",
        "import",
        registry_file(tmp_path, changed),
    )[0] == 0
    code, _, err = cli(
        app,
        capsys,
        "registry",
        "import",
        registry_file(tmp_path, definition()),
    )
    assert (code, err[0]["code"]) == (3, "ID_INPUT_CONFLICT")

    code, out, _ = cli(
        app,
        capsys,
        "request",
        SOURCE_ID,
    )
    request_path = tmp_path / "request.json"
    request_path.write_text(json.dumps(out[0]), encoding="utf-8")

    code, out, _ = cli(
        app,
        capsys,
        "registry",
        "revoke",
        SOURCE_ID,
        "--by",
        "tester",
    )
    assert (code, out[0]["approvalState"]) == (0, "REVOKED")
    assert cli(
        app,
        capsys,
        "registry",
        "revoke",
        SOURCE_ID,
        "--by",
        "tester",
    )[0] == 3

    code, _, err = cli(
        app,
        capsys,
        "request",
        SOURCE_ID,
    )
    assert (code, err[0]["code"]) == (2, "SOURCE_UNAPPROVED")

    code, _, err = cli(
        app,
        capsys,
        "submit",
        request_path,
    )
    assert (code, err[0]["code"]) == (2, "SOURCE_UNAPPROVED")


def test_import_rejects_invalid_files(
    app: App,
    tmp_path: Path,
    capsys: pytest.CaptureFixture[str],
) -> None:
    broken = tmp_path / "broken.json"
    broken.write_text("{", encoding="utf-8")
    cases = [
        broken,
        registry_file(tmp_path, {**definition(), "redirectHosts": ["spring.io"]}),
        registry_file(
            tmp_path,
            definition(),
            definition(),
        ),
        tmp_path / "missing.json",
    ]

    for path in cases:
        code, _, err = cli(
            app,
            capsys,
            "registry",
            "import",
            path,
        )

        assert (code, err[0]["code"]) == (2, "VALIDATION_FAILED")


def test_approve_unknown_source_exits_2(
    app: App,
    capsys: pytest.CaptureFixture[str],
) -> None:
    code, _, err = cli(
        app,
        capsys,
        "registry",
        "approve",
        "unknown",
        "--by",
        "tester",
        "--parser-profile",
        "spring-antora-reference@2",
    )

    assert (code, err[0]["code"]) == (2, "NOT_FOUND")


ENTRY_PATH = "/spring-boot/4.1/reference/index.html"


def probe(
    app: App,
    capsys: pytest.CaptureFixture[str],
    source_id: str = SOURCE_ID,
) -> tuple[int, list[dict[str, object]], list[dict[str, object]]]:
    return cli(
        app,
        capsys,
        "registry",
        "probe",
        source_id,
    )


BOOT3_DOCS = "spring-boot-project/spring-boot-docs/"
FRAMEWORK5_DOCS = "src/docs/asciidoc/"

# Documentation folders by project, the first one that a file uses must hold all its paths
DOCS = {
    "spring-boot": ("documentation/spring-boot-docs/", BOOT3_DOCS),
    "spring-framework": ("framework-docs/", FRAMEWORK5_DOCS),
}

REGISTRY_FILES = sorted((ROOT / "registry").glob("*.json"))

# Pages and includes, each with the entry file, of the versions registered before tools/register_version.py. They show
# when a rule changes the files; a new version needs no line here.
COUNTS = {
    "spring-boot-4.1.2": [1 + 89, 862],
    "spring-boot-4.0.9": [1 + 85, 810],
    "spring-boot-3.5.16": [1 + 83, 783],
    "spring-boot-4.0.10": [1 + 85, 811],
    "spring-boot-4.1.3": [1 + 89, 863],
    "spring-boot-4.2.0": [1 + 89, 867],
    "spring-boot-4.0.11": [1 + 85, 811],
    "spring-boot-4.1.4": [1 + 89, 863],
    "spring-boot-4.2.1": [1 + 89, 867],
    "spring-boot-3.5.15": [1 + 83, 783],
    "spring-boot-3.5.14": [1 + 83, 781],
    # Boot 2.7: the eight chapters in scope and legal.adoc, includes are only the files they read
    "spring-boot-2.7.18": [1 + 9, 1 + 458],
    # Framework: pages without the 7 pages the parser holds, includes are partials and framework-docs/src/main
    "spring-framework-7.1.0": [1 + 464 - 7, 1 + 5 + 499],
    "spring-framework-7.0.11": [1 + 464 - 7, 1 + 5 + 490],
    "spring-framework-7.1.1": [1 + 464 - 7, 1 + 5 + 499],
    "spring-framework-7.0.12": [1 + 464 - 7, 1 + 5 + 490],
    "spring-framework-6.2.19": [1 + 456 - 7, 1 + 5 + 360],
    # Framework 5.3: the ten chapters, includes are their parts and rsocket.adoc
    "spring-framework-5.3.39": [1 + 10, 1 + 33 + 1],
}


def test_counted_registry_files_are_all_there() -> None:
    assert set(COUNTS) <= {path.stem for path in REGISTRY_FILES}


@pytest.mark.parametrize("path", REGISTRY_FILES, ids=lambda path: path.stem)
def test_committed_git_registry_file_imports_two_blocked_path_lists(
    app: App,
    capsys: pytest.CaptureFixture[str],
    path: Path,
) -> None:
    project, version = path.stem.rsplit("-", 1)
    pinned = ROOT.parent / "pipeline/src/main/resources/legal" / path.stem / "source.json"
    commit = json.loads(pinned.read_text(encoding="utf-8"))["commit"]
    code, out, _ = cli(
        app,
        capsys,
        "registry",
        "import",
        path,
    )
    sources = json.loads(path.read_text(encoding="utf-8"))["sources"]
    root = f"/spring-projects/{project}/{commit}/"
    paths = [source["allowedPathPrefixes"] for source in sources]
    docs = next(docs for docs in DOCS[project] if any(prefix.startswith(root + docs) for prefix in paths[0]))

    assert code == 0
    assert [(row["sourceId"], row["approvalState"]) for row in out] == [
        (f"{project}-{version}-reference", "BLOCKED"),
        (f"{project}-{version}-reference-includes", "BLOCKED"),
    ]
    assert [len(prefixes) for prefixes in paths] == COUNTS.get(path.stem, [len(prefixes) for prefixes in paths])
    assert all(
        len(prefixes) > 1
        and prefixes[0] == root + "gradle.properties"
        and all(prefix.startswith(root + docs) for prefix in prefixes[1:])
        for prefixes in paths
    )


# Pages the Antora Framework profile holds in every version (project plan 43.211). The last three have content,
# so it is not searchable until the parser supports blocks inside list items.
FRAMEWORK_HELD_PAGES = (
    "core/appendix.adoc",
    "languages.adoc",
    "testing/appendix.adoc",
    "page-layout.adoc",
    "core/aop/ataspectj/pointcuts.adoc",
    "core/validation/beanvalidation.adoc",
    "testing/annotations/integration-spring/annotation-dirtiescontext.adoc",
)


@pytest.mark.parametrize(
    "path",
    [path for path in REGISTRY_FILES if path.stem.startswith("spring-framework-") and "-5.3." not in path.stem],
    ids=lambda path: path.stem,
)
def test_framework_registry_leaves_out_held_pages(path: Path) -> None:
    sources = json.loads(path.read_text(encoding="utf-8"))["sources"]
    pages = {
        prefix.split("/framework-docs/modules/ROOT/pages/", 1)[1]
        for prefix in sources[0]["allowedPathPrefixes"]
        if "/framework-docs/modules/ROOT/pages/" in prefix
    }

    assert pages.isdisjoint(FRAMEWORK_HELD_PAGES)
    assert {"index.adoc", "appendix.adoc", "core/aop/ataspectj.adoc"} <= pages


def test_boot2_registry_collects_the_chapters_in_scope() -> None:
    docs = BOOT3_DOCS + "src/docs/asciidoc/"
    path = ROOT / "registry" / "spring-boot-2.7.18.json"
    pages, includes = (
        {prefix.split("/" + docs, 1)[-1] for prefix in source["allowedPathPrefixes"]}
        for source in json.loads(path.read_text(encoding="utf-8"))["sources"]
    )
    chapters = {
        f"{name}.adoc"
        for name in (
            "actuator",
            "container-images",
            "data",
            "features",
            "io",
            "legal",
            "messaging",
            "using",
            "web",
        )
    }

    assert {page for page in pages if page.endswith(".adoc")} == chapters
    # Parts of the chapters and the shared attributes, not pages of their own
    assert {"attributes.adoc", "features/logging.adoc"} <= includes
    assert pages.isdisjoint(include for include in includes if include.endswith(".adoc"))


def test_framework5_registry_collects_the_ten_chapters() -> None:
    path = ROOT / "registry" / "spring-framework-5.3.39.json"
    pages, includes = (
        {prefix.split("/" + FRAMEWORK5_DOCS, 1)[-1] for prefix in source["allowedPathPrefixes"]}
        for source in json.loads(path.read_text(encoding="utf-8"))["sources"]
    )
    chapters = {
        f"{name}.adoc"
        for name in (
            "appendix",
            "core",
            "data-access",
            "index",
            "integration",
            "languages",
            "overview",
            "testing",
            "web",
            "web-reactive",
        )
    }

    assert {page for page in pages if page.endswith(".adoc")} == chapters
    # A part of web-reactive.adoc, not a page of its own
    assert "rsocket.adoc" in includes
    assert pages.isdisjoint(include for include in includes if include.endswith(".adoc"))


def test_probe_passes_stores_entry_and_allows_approval(
    settings: Settings,
    store: ObjectStore,
    pg: psycopg.Connection,
    tmp_path: Path,
    capsys: pytest.CaptureFixture[str],
) -> None:
    with serving(site(pages=5)) as server, connected_app(settings, LoopbackConnector(server.port)) as app:
        app.registry.import_file(registry_file(tmp_path, definition()))
        code, out, _ = probe(app, capsys)
        approved = app.registry.approve(
            SOURCE_ID,
            "tester",
            "spring-antora-reference@2",
        )

    entry = server.site[ENTRY_PATH]
    assert code == 0
    assert out[0]["probeState"] == "PASSED"
    assert (out[0]["probeVersion"], out[0]["navCount"]) == ("4.1.3", 5)
    assert out[0]["raw"]["contentHash"] == "sha256:" + hashlib.sha256(entry).hexdigest()
    assert store.get(out[0]["raw"]["objectKey"]) == entry
    assert [record.path for record in server.records] == ["/robots.txt", ENTRY_PATH]
    assert approved.approval_state == "APPROVED"
    assert (
        pg
        .execute("SELECT count(*) FROM collector.http_sends WHERE job_id IS NULL AND probe_source = %s", (SOURCE_ID,))
        .fetchone()
    ) == (2,)


@pytest.mark.parametrize(
    ("served", "reply", "version"),
    [
        (site(version="4.1.4", pages=3), None, "4.1.4"),
        (site(pages=3), Reply(status=302, headers={"Location": "https://docs.spring.io/spring-boot/4.1/"}), None),
        (site(pages=3), Reply(status=503, body=b""), None),
    ],
)
def test_probe_fails_on_other_version_redirect_or_error(
    settings: Settings,
    pg: psycopg.Connection,
    tmp_path: Path,
    capsys: pytest.CaptureFixture[str],
    served: dict[str, bytes],
    reply: Reply | None,
    version: str | None,
) -> None:
    with serving(served) as server, connected_app(settings, LoopbackConnector(server.port)) as app:
        app.registry.import_file(registry_file(tmp_path, definition()))

        if reply is not None:
            server.scripts[ENTRY_PATH] = [reply]

        code, out, _ = probe(app, capsys)
        approve = cli(
            app,
            capsys,
            "registry",
            "approve",
            SOURCE_ID,
            "--by",
            "tester",
            "--parser-profile",
            "spring-antora-reference@2",
        )

    assert (code, out[0]["probeState"], out[0]["probeVersion"]) == (4, "FAILED", version)
    assert server.total() == 2
    assert probe_state(pg) == ("FAILED", "BLOCKED")
    assert approve[0] == 3


@pytest.mark.parametrize(
    ("version", "code", "state"),
    [
        ("4.1.2", 0, "PASSED"),
        ("4.1.3", 4, "FAILED"),
    ],
)
def test_probe_reads_the_git_blob_version_file(
    settings: Settings,
    store: ObjectStore,
    tmp_path: Path,
    capsys: pytest.CaptureFixture[str],
    version: str,
    code: int,
    state: str,
) -> None:
    entry = f"/spring-projects/spring-boot/{FAKE_COMMIT}/gradle.properties"
    body = f"# synthetic\nversion={version}\n".encode()

    with serving({entry: body}) as server, connected_app(settings, LoopbackConnector(server.port)) as app:
        app.registry.import_file(registry_file(tmp_path, git_definition()))
        exit_code, out, _ = probe(
            app,
            capsys,
            "spring-boot-4.1.2-reference",
        )

    assert (exit_code, out[0]["probeState"], out[0]["probeVersion"]) == (code, state, version)
    assert out[0]["navCount"] == 0
    assert out[0]["raw"]["objectKey"].endswith(".txt")
    assert store.get(out[0]["raw"]["objectKey"]) == body
    assert [record.path for record in server.records] == ["/robots.txt", entry]


class RedefiningConnector:
    """entry 연결 직전에 정의를 다시 import"""

    def __init__(
        self,
        inner: LoopbackConnector,
        redefine: Callable[[], None],
    ) -> None:
        self._inner = inner
        self._redefine = redefine

    def open(
        self,
        url: str,
        headers: Mapping[str, str],
        deadline: float,
        connect_timeout: float,
        read_timeout: float,
    ) -> RawResponse:
        if url.endswith("index.html"):
            self._redefine()

        return self._inner.open(
            url,
            headers,
            deadline,
            connect_timeout,
            read_timeout,
        )


def test_probe_is_dropped_when_the_definition_changes_meanwhile(
    settings: Settings,
    pg: psycopg.Connection,
    tmp_path: Path,
    capsys: pytest.CaptureFixture[str],
) -> None:
    (tmp_path / "changed").mkdir()
    changed = registry_file(tmp_path / "changed", {**definition(), "versionRuleId": "antora-meta-version-v2"})

    with serving(site(pages=3)) as server:
        connector = RedefiningConnector(LoopbackConnector(server.port), lambda: app.registry.import_file(changed))

        with connected_app(settings, connector) as app:
            app.registry.import_file(registry_file(tmp_path, definition()))
            code, _, err = probe(app, capsys)

    assert (code, err[0]["code"]) == (3, "INVALID_TRANSITION")
    assert probe_state(pg) == ("NONE", "BLOCKED")


def test_probe_refuses_unknown_approved_and_contactless_runs(
    settings: Settings,
    tmp_path: Path,
    capsys: pytest.CaptureFixture[str],
) -> None:
    with serving(site(pages=3)) as server:
        with connected_app(settings, LoopbackConnector(server.port)) as app:
            unknown = probe(app, capsys, "unknown")
            approve_sources(
                app,
                settings,
                tmp_path,
                definition(),
            )
            approved = probe(app, capsys)

        with connected_app(replace(settings, contact=""), LoopbackConnector(server.port)) as app:
            app.registry.import_file(
                registry_file(tmp_path, definition("spring-framework-7.0.1-reference", "7.0.1")),
            )
            contactless = probe(app, capsys, "spring-framework-7.0.1-reference")

    assert (unknown[0], unknown[2][0]["code"]) == (2, "NOT_FOUND")
    assert (approved[0], approved[2][0]["code"]) == (3, "INVALID_TRANSITION")
    assert (contactless[0], contactless[2][0]["code"]) == (2, "VALIDATION_FAILED")
    assert server.total() == 0
