"""Checks for plugin/scripts/fetch.sh against a fake release server (local HTTPS, http.server). Stdlib only.

Every case runs under each POSIX shell found: sh, dash and bash --posix. A test CA in CURL_CA_BUNDLE keeps the
script's https-only curl as it is. Fakes in front of PATH stand in for sleep (records the pause), uname, sysctl,
cygpath and java (Windows: the user's Java copied into the version directory).

On a Windows runner (Git Bash) nothing but sleep is faked: real cygpath, kill -0 on Git Bash pids and the runner's
Java 21 in JAVA_HOME, copied into the version directory; JAVA_HOME_17_X64 gives the Java 17 case.
"""

import hashlib
import http.server
import io
import json
import os
import platform
import shutil
import ssl
import subprocess
import tarfile
import tempfile
import threading
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
FETCH = ROOT / "plugin" / "scripts" / "fetch.sh"
LOCK = ROOT / "plugin" / "scripts" / "assets.lock"
VERSION = "9.9.9"
WINDOWS = platform.system() == "Windows"
# Windows: every shell from Git's usr/bin, because CreateProcess looks in System32 (bash.exe there is the WSL launcher)
# before PATH
SHELL_DIR = os.path.dirname(shutil.which("sh") or "") if WINDOWS else None
SHELLS = [
    [shutil.which(shell[0], path=SHELL_DIR), *shell[1:]]
    for shell in (["sh"], ["dash"], ["bash", "--posix"])
    if shutil.which(shell[0], path=SHELL_DIR)
]
SUPPORTED_HOST = (platform.system(), platform.machine()) in {
    ("Darwin", "arm64"),
    ("Linux", "x86_64"),
    ("Linux", "aarch64"),
    ("Windows", "AMD64"),
}
# the runtime is a downloaded tar everywhere but on Windows, where it is the user's Java (the local row)
TAR_RUNTIME = SUPPORTED_HOST and not WINDOWS


def sha256(data):
    return hashlib.sha256(data).hexdigest()


def shell_pid(shell, script):
    """Starts `script` in the shell under test and returns (process, the shell's own $$): Git Bash kill -0 knows
    only Git Bash pids, not the Windows pid that Python sees."""
    process = subprocess.Popen([*shell, "-c", f"echo $$; {script}"], stdout=subprocess.PIPE, text=True)
    return process, process.stdout.readline().strip()


def runtime_tar(with_java=True):
    """A runtime archive in the release layout: bin/java and release at the top, no wrapping folder."""
    out = io.BytesIO()
    with tarfile.open(fileobj=out, mode="w:gz") as tar:
        files = {"release": b'JAVA_VERSION="21"\n'}
        if with_java:
            files["bin/java"] = b"#!/bin/sh\necho fake java\n"
        for name, data in files.items():
            info = tarfile.TarInfo(name)
            info.size = len(data)
            info.mode = 0o755
            tar.addfile(info, io.BytesIO(data))
    return out.getvalue()


def unpinned_lock():
    """The committed assets.lock with the server row set back to placeholders, so the test holds after a pin PR too"""
    lines = []
    for line in LOCK.read_bytes().split(b"\n"):
        fields = line.split()
        if fields[:1] == [b"server"]:
            line = b"  ".join(fields[:3] + [b"<bytes>", b"<sha256>"] + fields[5:])
        lines.append(line)
    return b"\n".join(lines)


class Release(http.server.BaseHTTPRequestHandler):
    """GET with Range; `failures[path]` lists status codes answered before the file."""

    files = {}
    failures = {}
    requests = []

    def do_GET(self):
        Release.requests.append((self.path, self.headers.get("Range")))
        planned = Release.failures.get(self.path)
        if planned:
            self.send_error(planned.pop(0))
            return
        data = Release.files.get(self.path)
        if data is None:
            self.send_error(404)
            return
        start = 0
        if self.headers.get("Range", "").startswith("bytes="):
            start = int(self.headers["Range"][6:].split("-")[0])
            if start >= len(data):
                self.send_response(416)
                self.send_header("Content-Range", f"bytes */{len(data)}")
                self.end_headers()
                return
            self.send_response(206)
            self.send_header("Content-Range", f"bytes {start}-{len(data) - 1}/{len(data)}")
        else:
            self.send_response(200)
        self.send_header("Content-Length", str(len(data) - start))
        self.end_headers()
        self.wfile.write(data[start:])

    def log_message(self, *args):
        pass


@unittest.skipUnless(SHELLS and shutil.which("openssl") and shutil.which("curl"), "needs sh, openssl and curl")
class FetchShTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.work = Path(tempfile.mkdtemp(prefix="fetch-sh-"))
        cert, key = cls.work / "cert.pem", cls.work / "key.pem"
        subprocess.run(
            ["openssl", "req", "-x509", "-newkey", "rsa:2048", "-nodes", "-days", "2", "-subj", "/CN=localhost",
             "-addext", "subjectAltName=DNS:localhost", "-keyout", str(key), "-out", str(cert)],
            check=True, capture_output=True,
        )
        cls.server = http.server.ThreadingHTTPServer(("localhost", 0), Release)
        context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        context.load_cert_chain(cert, key)
        cls.server.socket = context.wrap_socket(cls.server.socket, server_side=True)
        threading.Thread(target=cls.server.serve_forever, daemon=True).start()
        cls.base = f"https://localhost:{cls.server.server_address[1]}"
        cls.cert = cert
        # Schannel curl (Git for Windows) ignores CURL_CA_BUNDLE and reads a CA file only from --cacert or a config file
        cls.curl_home = cls.work / "curl-home"
        cls.curl_home.mkdir()
        (cls.curl_home / ".curlrc").write_text(f'cacert = "{cert.as_posix()}"\nssl-revoke-best-effort\n')
        cls.runtime = runtime_tar()
        cls.jar = os.urandom(300_000)
        cls.model = os.urandom(50_000)
        Release.files = {"/runtime.tar.gz": cls.runtime, "/server.jar": cls.jar, "/model.onnx": cls.model}

        # fakes: sleep records its argument; the others print what a test puts in FAKE_* variables
        cls.fakes = cls.work / "fakes"
        cls.fakes.mkdir()
        scripts = {
            "sleep": 'echo "$1" >> "$FAKE_SLEEP_LOG"\n',
            "uname": 'case $1 in -s) echo "$FAKE_UNAME_S" ;; *) echo "$FAKE_UNAME_M" ;; esac\n',
            "sysctl": 'echo "$FAKE_ARM64"\n',
            "cygpath": 'echo "$2"\n',
        }
        cls.only_sleep = cls.work / "only-sleep"
        cls.only_sleep.mkdir()
        for name, body in scripts.items():
            for folder in (cls.fakes, cls.only_sleep) if name == "sleep" else (cls.fakes,):
                path = folder / name
                path.write_text("#!/bin/sh\n" + body)
                path.chmod(0o755)

    @classmethod
    def tearDownClass(cls):
        cls.server.shutdown()
        shutil.rmtree(cls.work, ignore_errors=True)

    def setUp(self):
        Release.failures = {}
        Release.requests = []

    def lock(self, server_sha=None, server_path="/server.jar", runtime=None, version=VERSION):
        runtime = self.runtime if runtime is None else runtime
        rows = [f"runtime {platform} tar {len(runtime)} {sha256(runtime)} {self.base}/runtime.tar.gz {version}/runtime"
                for platform in ("osx-aarch64", "linux-x64", "linux-aarch64")]
        rows += [
            f"runtime win-x64 local - - - {version}/runtime",
            f"server any file {len(self.jar)} {server_sha or sha256(self.jar)} {self.base}{server_path} {version}/app/mcp-server.jar",
            f"model any file {len(self.model)} {sha256(self.model)} {self.base}/model.onnx cache/models/m/onnx/model.onnx",
        ]
        return "# group platform kind bytes sha256 url path\n" + "\n".join(rows) + "\n"

    def run_fetch(self, shell, groups, lock, data=None, fakes=None, env=None):
        """fetch.sh in a fresh (or the given) data directory; returns (process, data directory)."""
        data = data or Path(tempfile.mkdtemp(dir=self.work))
        lock_file = data.parent / f"{data.name}.lock"
        lock_file.write_bytes(lock.encode() if isinstance(lock, str) else lock)
        run_env = {
            # Windows programs need SYSTEMROOT and the rest of the environment; JAVA_HOME is the runner's Java 21
            **(os.environ if WINDOWS else {}),
            "PATH": f"{fakes or self.only_sleep}{os.pathsep}{os.environ['PATH']}",
            "HOME": str(self.work),
            "CLAUDE_PLUGIN_DATA": str(data),
            "DOCLENS_ASSETS_LOCK": str(lock_file),
            "CURL_CA_BUNDLE": str(self.cert),
            **({"CURL_HOME": str(self.curl_home)} if WINDOWS else {}),
            "FAKE_SLEEP_LOG": str(data.parent / f"{data.name}.sleep"),
            **(env or {}),
        }
        process = subprocess.run([*shell, str(FETCH), *groups], env=run_env, capture_output=True, text=True, timeout=120)
        return process, data

    def log(self, data):
        return [line.split() for line in (data / "fetch.log").read_text().splitlines()]

    def sleeps(self, data):
        path = data.parent / f"{data.name}.sleep"
        return path.read_text().split() if path.exists() else []

    def context(self, process):
        """The single stdout line, which must be hook JSON with additionalContext."""
        lines = process.stdout.splitlines()
        self.assertEqual(1, len(lines), process.stdout)
        output = json.loads(lines[0])["hookSpecificOutput"]
        self.assertEqual("SessionStart", output["hookEventName"])
        return output["additionalContext"]

    def test_syntax(self):
        for shell in SHELLS:
            with self.subTest(shell=shell):
                subprocess.run([*shell, "-n", str(FETCH)], check=True)

    @unittest.skipUnless(TAR_RUNTIME, "host platform has no DocLens runtime tar")
    def test_first_install_then_marker_only(self):
        for shell in SHELLS:
            with self.subTest(shell=shell):
                process, data = self.run_fetch(shell, ["runtime", "server", "model"], self.lock())
                self.assertEqual(0, process.returncode, process.stderr)
                self.assertIn("DocLens: server ready", self.context(process))
                self.assertTrue((data / VERSION / "runtime" / "bin" / "java").is_file())
                self.assertEqual(sha256(self.runtime), (data / f"{VERSION}/runtime.sha256").read_text().strip())
                self.assertEqual(self.jar, (data / VERSION / "app" / "mcp-server.jar").read_bytes())
                self.assertEqual(self.model, (data / "cache/models/m/onnx/model.onnx").read_bytes())
                log = self.log(data)
                self.assertEqual(["runtime", "mcp-server.jar", "model.onnx"], [row[3] for row in log])
                self.assertEqual({"ok"}, {row[4] for row in log})
                self.assertEqual([len(self.runtime), len(self.jar), len(self.model)], [int(row[6]) for row in log])
                self.assertEqual(9, len(log[0]))
                self.assertEqual([], os.listdir(data / "tmp"))

                before = len(Release.requests)
                again, _ = self.run_fetch(shell, ["runtime", "server", "model"], self.lock(), data=data)
                self.assertEqual((0, ""), (again.returncode, again.stdout))
                self.assertEqual(before, len(Release.requests))

    @unittest.skipUnless(SUPPORTED_HOST, "host platform has no DocLens runtime")
    def test_hand_copied_file_is_checked_once(self):
        for shell in SHELLS:
            with self.subTest(shell=shell):
                data = Path(tempfile.mkdtemp(dir=self.work))
                model = data / "cache/models/m/onnx/model.onnx"
                model.parent.mkdir(parents=True)
                model.write_bytes(self.model)
                process, _ = self.run_fetch(shell, ["model"], self.lock(), data=data)
                self.assertEqual((0, ""), (process.returncode, process.stdout), process.stderr)
                self.assertEqual(sha256(self.model), Path(f"{model}.sha256").read_text().strip())
                self.assertEqual([], Release.requests)

    @unittest.skipUnless(SUPPORTED_HOST, "host platform has no DocLens runtime")
    def test_live_part_of_another_session_is_busy(self):
        for shell in SHELLS:
            with self.subTest(shell=shell):
                Release.requests = []
                data = Path(tempfile.mkdtemp(dir=self.work))
                (data / "tmp").mkdir()
                owner, pid = shell_pid(shell, "exec sleep 60")
                try:
                    (data / "tmp" / f"{sha256(self.jar)}.{pid}.part").write_bytes(self.jar[:100])
                    process, _ = self.run_fetch(shell, ["server", "model"], self.lock(), data=data)
                finally:
                    owner.kill()
                    owner.wait()
                    owner.stdout.close()
                self.assertEqual((0, ""), (process.returncode, process.stdout), process.stderr)
                self.assertEqual([["mcp-server.jar", "busy"]], [row[3:5] for row in self.log(data)])
                self.assertEqual([], Release.requests)
                self.assertFalse((data / VERSION / "app" / "mcp-server.jar").exists())

    @unittest.skipUnless(SUPPORTED_HOST, "host platform has no DocLens runtime")
    def test_part_of_a_dead_process_is_continued(self):
        for shell in SHELLS:
            with self.subTest(shell=shell):
                Release.requests = []
                data = Path(tempfile.mkdtemp(dir=self.work))
                (data / "tmp").mkdir()
                gone, pid = shell_pid(shell, "true")
                gone.wait()
                gone.stdout.close()
                half = len(self.jar) // 2
                (data / "tmp" / f"{sha256(self.jar)}.{pid}.part").write_bytes(self.jar[:half])
                process, _ = self.run_fetch(shell, ["server"], self.lock(), data=data)
                self.assertEqual(0, process.returncode, process.stderr)
                # the runtime is missing, so no ready line
                self.assertEqual("", process.stdout)
                self.assertEqual(self.jar, (data / VERSION / "app" / "mcp-server.jar").read_bytes())
                self.assertEqual([("/server.jar", f"bytes={half}-")], Release.requests)
                self.assertEqual(len(self.jar) - half, int(self.log(data)[0][6]))

    @unittest.skipUnless(SUPPORTED_HOST, "host platform has no DocLens runtime")
    def test_checksum_mismatch_fails(self):
        for shell in SHELLS:
            with self.subTest(shell=shell):
                process, data = self.run_fetch(shell, ["server"], self.lock(server_sha="0" * 64))
                self.assertEqual((1, ""), (process.returncode, process.stdout))
                self.assertEqual(["fail", "mismatch"], self.log(data)[0][4:6])
                self.assertFalse((data / VERSION / "app" / "mcp-server.jar").exists())
                self.assertEqual([], os.listdir(data / "tmp"))

    @unittest.skipUnless(SUPPORTED_HOST, "host platform has no DocLens runtime")
    def test_http_404_fails_after_five_attempts(self):
        for shell in SHELLS:
            with self.subTest(shell=shell):
                Release.requests = []
                process, data = self.run_fetch(shell, ["server"], self.lock(server_path="/missing.jar"))
                self.assertEqual(1, process.returncode)
                self.assertEqual(["fail", "curl-22/http-404"], self.log(data)[0][4:6])
                self.assertEqual(5, len(Release.requests))
                self.assertEqual(["3", "5", "7", "9"], self.sleeps(data))

    @unittest.skipUnless(SUPPORTED_HOST, "host platform has no DocLens runtime")
    def test_http_5xx_is_retried(self):
        for shell in SHELLS:
            with self.subTest(shell=shell):
                Release.failures = {"/server.jar": [503, 500]}
                process, data = self.run_fetch(shell, ["server"], self.lock())
                self.assertEqual(0, process.returncode, process.stderr)
                self.assertEqual(self.jar, (data / VERSION / "app" / "mcp-server.jar").read_bytes())
                # 503 and 429 wait 30 s per attempt, other failures 2 s per attempt plus 1
                self.assertEqual(["30", "5"], self.sleeps(data))
                row = self.log(data)[0]
                self.assertEqual("ok", row[4])
                self.assertEqual(3, len(row[7].split("+")))

    @unittest.skipUnless(SUPPORTED_HOST, "host platform has no DocLens runtime")
    def test_keeps_current_and_most_recent_other_version(self):
        for shell in SHELLS:
            with self.subTest(shell=shell):
                data = Path(tempfile.mkdtemp(dir=self.work))
                for age, version in enumerate(("0.4.0", "0.4.0-rc.1", "0.3.0")):
                    folder = data / version / "runtime" / "bin"
                    folder.mkdir(parents=True)
                    (folder / "java").write_text("old")
                    (data / version / "runtime.sha256").write_text("old\n")
                    stamp = 1_700_000_000 - age * 1000
                    os.utime(data / version, (stamp, stamp))
                # the server row names the version to keep
                process, _ = self.run_fetch(shell, ["server"], self.lock(), data=data)
                self.assertEqual(0, process.returncode, process.stderr)
                versions = sorted(path.name for path in data.iterdir() if path.name[0].isdigit())
                self.assertEqual(["0.4.0", VERSION], versions)

    @unittest.skipUnless(SUPPORTED_HOST, "host platform has no DocLens runtime")
    def test_crlf_lock_without_last_newline(self):
        for shell in SHELLS:
            with self.subTest(shell=shell):
                lock = self.lock().rstrip("\n").replace("\n", "\r\n")
                process, data = self.run_fetch(shell, ["runtime", "server"], lock)
                self.assertEqual(0, process.returncode, process.stderr)
                self.assertIn("server ready", self.context(process))
                self.assertTrue((data / VERSION / "app" / "mcp-server.jar").is_file())

    @unittest.skipUnless(TAR_RUNTIME, "host platform has no DocLens runtime tar")
    def test_runtime_without_java_keeps_the_checked_part(self):
        broken = runtime_tar(with_java=False)
        Release.files["/broken.tar.gz"] = broken
        lock = self.lock(runtime=broken).replace("/runtime.tar.gz", "/broken.tar.gz")
        for shell in SHELLS:
            with self.subTest(shell=shell):
                process, data = self.run_fetch(shell, ["runtime", "server"], lock)
                self.assertEqual(1, process.returncode)
                self.assertEqual(["fail", "install"], self.log(data)[0][4:6])
                self.assertFalse((data / f"{VERSION}/runtime.sha256").exists())
                self.assertEqual(1, len([name for name in os.listdir(data / "tmp") if name.endswith(".part")]))

    def test_unpinned_lock_exits_2(self):
        for shell in SHELLS:
            with self.subTest(shell=shell):
                process, data = self.run_fetch(shell, ["server"], unpinned_lock())
                self.assertEqual((2, ""), (process.returncode, process.stdout))
                self.assertEqual(["mcp-server.jar", "unpinned"], self.log(data)[0][3:5])

    @unittest.skipIf(WINDOWS, "fake uname; the Windows runner is a supported platform")
    def test_unsupported_platform_is_a_notice(self):
        cases = {
            ("FreeBSD", "amd64", "0"): "DocLens: FreeBSD is not supported.",
            ("Darwin", "x86_64", "0"): "DocLens: Intel Mac (osx-x64) is not supported.",
            ("Linux", "riscv64", "0"): "DocLens: Linux riscv64 is not supported.",
        }
        for shell in SHELLS:
            for (system, machine, arm64), text in cases.items():
                with self.subTest(shell=shell, system=system, machine=machine):
                    fakes = {"FAKE_UNAME_S": system, "FAKE_UNAME_M": machine, "FAKE_ARM64": arm64}
                    process, data = self.run_fetch(shell, ["runtime"], self.lock(), fakes=self.fakes, env=fakes)
                    self.assertEqual(0, process.returncode, process.stderr)
                    self.assertTrue(self.context(process).startswith(text))
                    self.assertFalse((data / "fetch.log").exists())

    @unittest.skipIf(WINDOWS, "fake cygpath and java; the real ones are tested below")
    def test_windows_copies_the_users_java(self):
        for shell in SHELLS:
            for spec in ("21", "17"):
                with self.subTest(shell=shell, spec=spec):
                    jdk = Path(tempfile.mkdtemp(dir=self.work))
                    (jdk / "bin").mkdir()
                    (jdk / "lib").mkdir()
                    (jdk / "lib" / "modules").write_text("modules")
                    java = jdk / "bin" / "java"
                    java.write_text(
                        "#!/bin/sh\n"
                        f"printf 'Property settings:\\r\\n    java.home = {jdk}\\r\\n"
                        f"    java.specification.version = {spec}\\r\\n' >&2\n"
                    )
                    java.chmod(0o755)
                    env = {"FAKE_UNAME_S": "MINGW64_NT-10.0-19045", "FAKE_UNAME_M": "x86_64", "JAVA_HOME": str(jdk)}
                    process, data = self.run_fetch(shell, ["runtime", "server"], self.lock(), fakes=self.fakes, env=env)
                    self.assertEqual(0, process.returncode, process.stderr)
                    runtime = data / VERSION / "runtime"
                    if spec == "21":
                        self.assertIn("server ready", self.context(process))
                        self.assertEqual("modules", (runtime / "lib" / "modules").read_text())
                        self.assertEqual("local", (data / f"{VERSION}/runtime.sha256").read_text().strip())
                        self.assertEqual(["runtime", "ok"], self.log(data)[0][3:5])
                        self.assertTrue(java.is_file())
                    else:
                        self.assertIn("Windows needs Java 21 or later", self.context(process))
                        self.assertEqual([["runtime", "fail", "java"]], [row[3:6] for row in self.log(data)])
                        self.assertFalse(runtime.exists())

    @unittest.skipUnless(WINDOWS, "real Git Bash, cygpath and Java")
    def test_real_windows_first_install_copies_java(self):
        for shell in SHELLS:
            with self.subTest(shell=shell):
                Release.requests = []
                process, data = self.run_fetch(shell, ["runtime", "server", "model"], self.lock())
                self.assertEqual(0, process.returncode, process.stderr)
                self.assertIn("DocLens: server ready", self.context(process))
                self.assertEqual("local", (data / f"{VERSION}/runtime.sha256").read_text().strip())
                # the path .mcp.json gives, without .exe
                java = subprocess.run([str(data / VERSION / "runtime" / "bin" / "java"), "-version"], capture_output=True, text=True)
                self.assertEqual(0, java.returncode, java.stderr)
                self.assertIn('version "21', java.stderr)
                self.assertEqual(self.jar, (data / VERSION / "app" / "mcp-server.jar").read_bytes())
                log = self.log(data)
                self.assertEqual(
                    [["runtime", "ok", "0"], ["mcp-server.jar", "ok", str(len(self.jar))], ["model.onnx", "ok", str(len(self.model))]],
                    [[row[3], row[4], row[6]] for row in log],
                )
                self.assertEqual([], os.listdir(data / "tmp"))

                before = len(Release.requests)
                again, _ = self.run_fetch(shell, ["runtime", "server", "model"], self.lock(), data=data)
                self.assertEqual((0, ""), (again.returncode, again.stdout), again.stderr)
                self.assertEqual(before, len(Release.requests))

    @unittest.skipUnless(WINDOWS and os.environ.get("JAVA_HOME_17_X64"), "Windows runner with Java 17 from setup-java")
    def test_real_windows_java_17_is_a_notice(self):
        for shell in SHELLS:
            with self.subTest(shell=shell):
                env = {"JAVA_HOME": os.environ["JAVA_HOME_17_X64"]}
                process, data = self.run_fetch(shell, ["runtime", "server"], self.lock(), env=env)
                self.assertEqual(0, process.returncode, process.stderr)
                self.assertIn("Windows needs Java 21 or later", self.context(process))
                self.assertEqual([["runtime", "fail", "java"]], [row[3:6] for row in self.log(data)])
                self.assertFalse((data / VERSION / "runtime").exists())


if __name__ == "__main__":
    unittest.main()
