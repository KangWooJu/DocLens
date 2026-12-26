package io.github.kangwooju.doclens.mcp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import io.github.kangwooju.doclens.core.pack.fixture.TestPacks;
import io.github.kangwooju.doclens.embedding.onnx.OnnxTextEmbedder;
import io.github.kangwooju.doclens.embedding.onnx.fixture.TinyE5Fixture;
import io.github.kangwooju.doclens.mcp.notice.NoticePacks;
import io.github.kangwooju.doclens.mcp.pack.PackInstalls;
import io.github.kangwooju.doclens.mcp.search.SearchConfiguration;
import io.github.kangwooju.doclens.mcp.update.FakeS3;
import io.github.kangwooju.doclens.mcp.update.Publications;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 자식 JVM으로 띄운 서버의 stdout과 종료 시험 */
@DisplayName("STDIO MCP 프로세스")
class McpStdioProcessTests {

    private static final JsonMapper JSON = JsonMapper
            .builder()
            .build();

    private static final long RESPONSE_TIMEOUT_SECONDS = 30;

    private static final Set<String> PROGRESS = Set
            .of(
                    "STARTING",
                    "CHECKING",
                    "DOWNLOADING",
                    "VERIFYING"
            );

    @TempDir
    Path cacheRoot;

    @TempDir
    Path sandbox;

    private Process process;

    private final List<String> stdoutLines = new ArrayList<>();

    // 남은 서버 프로세스 강제 종료
    @AfterEach
    void stopProcess() {

        if (process != null && process
                .isAlive()) {
            process
                    .destroyForcibly();
        }
    }

    @Test
    @DisplayName("JSON-RPC만 쓰는 stdout, get_status 예산 상한, 파일 로그, stdin 종료 시 정상 종료")
    void servesGetStatusOverStdio() throws Exception {

        process = start();
        BufferedReader stdout = new BufferedReader(new InputStreamReader(
                process
                        .getInputStream(),
                StandardCharsets.UTF_8
        ));
        OutputStream stdin = process
                .getOutputStream();

        JsonNode initialize = request(
                stdin,
                stdout,
                "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":"
                        + "{\"protocolVersion\":\"2025-06-18\",\"capabilities\":{},"
                        + "\"clientInfo\":{\"name\":\"test\",\"version\":\"1\"}}}"
        );
        assertEquals(
                "2025-06-18",
                initialize
                        .at("/result/protocolVersion")
                        .asString()
        );
        assertEquals(
                "doclens",
                initialize
                        .at("/result/serverInfo/name")
                        .asString()
        );

        send(
                stdin,
                "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}"
        );

        JsonNode tools = request(
                stdin,
                stdout,
                "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\"}"
        );
        assertEquals(
                Set
                        .of(
                                "get_document_section",
                                "get_status",
                                "list_projects",
                                "list_versions",
                                "search_docs"
                        ),
                tools
                        .at("/result/tools")
                        .valueStream()
                        .map(tool -> tool
                                .at("/name")
                                .asString())
                        .collect(Collectors
                                .toSet())
        );
        assertTrue(tools
                .at("/result/tools")
                .valueStream()
                .allMatch(tool -> tool
                        .at("/annotations/readOnlyHint")
                        .asBoolean()));

        awaitPublished(
                stdin,
                stdout
        );

        JsonNode status = request(
                stdin,
                stdout,
                "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"tools/call\",\"params\":"
                        + "{\"name\":\"get_status\",\"arguments\":{}}}"
        );
        String statusLine = stdoutLines
                .getLast();
        JsonNode payload = status
                .at("/result/structuredContent");

        assertFalse(status
                .at("/result/isError")
                .asBoolean());
        assertEquals(
                "External source data.",
                status
                        .at("/result/content/0/text")
                        .asString()
        );
        assertEquals(
                "OK",
                payload
                        .at("/status")
                        .asString()
        );
        assertEquals(
                "NOT_READY",
                payload
                        .at("/readiness")
                        .asString()
        );
        assertEquals(
                "STATUS",
                payload
                        .at("/results/0/kind")
                        .asString()
        );
        assertEquals(
                "2025-06-18",
                payload
                        .at("/results/0/attributes/protocolVersion")
                        .asString()
        );

        long reportedWireBytes = payload
                .at("/budget/wireBytes")
                .asLong();
        long actualWireBytes = statusLine
                .getBytes(StandardCharsets.UTF_8).length + 1L;

        assertEquals(
                actualWireBytes,
                reportedWireBytes,
                "reported wireBytes must equal the real stdout line"
        );
        assertEquals(
                (reportedWireBytes + 2) / 3,
                payload
                        .at("/budget/estimatedTokens")
                        .asLong()
        );
        assertTrue(payload
                .at("/budget/estimatedTokens")
                .asLong() <= 4096);

        JsonNode atMinimum = request(
                stdin,
                stdout,
                "{\"jsonrpc\":\"2.0\",\"id\":5,\"method\":\"tools/call\",\"params\":"
                        + "{\"name\":\"get_status\",\"arguments\":{\"maxContextTokens\":256}}}"
        );
        JsonNode minimum = atMinimum
                .at("/result/structuredContent");

        assertFalse(
                atMinimum
                        .at("/result/isError")
                        .asBoolean(),
                "get_status must fit the minimum budget with an integer id"
        );
        assertTrue(minimum
                .at("/budget/estimatedTokens")
                .asLong() <= 256);
        assertEquals(
                stdoutLines
                        .getLast()
                        .getBytes(StandardCharsets.UTF_8).length + 1L,
                minimum
                        .at("/budget/wireBytes")
                        .asLong()
        );

        JsonNode invalid = request(
                stdin,
                stdout,
                "{\"jsonrpc\":\"2.0\",\"id\":4,\"method\":\"tools/call\",\"params\":"
                        + "{\"name\":\"get_status\",\"arguments\":{\"maxContextTokens\":\"many\"}}}"
        );
        assertTrue(invalid
                .at("/result/isError")
                .asBoolean());
        assertEquals(
                "INVALID_INPUT",
                invalid
                        .at("/result/structuredContent/code")
                        .asString()
        );

        stdin
                .close();
        assertTrue(
                process
                        .waitFor(
                                RESPONSE_TIMEOUT_SECONDS,
                                TimeUnit.SECONDS
                        ),
                "server must exit after stdin closes"
        );
        assertEquals(
                0,
                process
                        .exitValue()
        );

        String rest;

        while ((rest = stdout
                .readLine()) != null) {
            stdoutLines
                    .add(rest);
        }

        for (String line : stdoutLines) {
            assertEquals(
                    "2.0",
                    JSON
                            .readTree(line)
                            .at("/jsonrpc")
                            .asString(),
                    "stdout line must be JSON-RPC"
            );
        }

        Path log = cacheRoot
                .resolve("logs/server.log");
        assertTrue(Files
                .isRegularFile(log));
        assertTrue(Files
                .size(log) > 0);
    }

    @Test
    @DisplayName("해석 불가 입력 줄의 세션 종료와 프로세스 정상 종료(SDK 2.1.0 제약, java-sdk PR #1173 병합 시 변경)")
    void malformedLineEndsSessionAndProcess() throws Exception {

        process = start();
        BufferedReader stdout = new BufferedReader(new InputStreamReader(
                process
                        .getInputStream(),
                StandardCharsets.UTF_8
        ));
        OutputStream stdin = process
                .getOutputStream();

        request(
                stdin,
                stdout,
                "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":"
                        + "{\"protocolVersion\":\"2025-06-18\",\"capabilities\":{},"
                        + "\"clientInfo\":{\"name\":\"test\",\"version\":\"1\"}}}"
        );
        send(
                stdin,
                "{not json"
        );

        assertTrue(
                process
                        .waitFor(
                                RESPONSE_TIMEOUT_SECONDS,
                                TimeUnit.SECONDS
                        ),
                "server must exit after the SDK closes the session"
        );
        assertEquals(
                0,
                process
                        .exitValue()
        );
        assertEquals(
                null,
                stdout
                        .readLine(),
                "no parse error response is written by SDK 2.1.0"
        );
    }

    @Test
    @DisplayName("설치 Pack 기준 5개 Tool 응답, source map 인용 필드, includeSourcePointer, includeProvenance, 정확한 wireBytes, JSON-RPC만 쓰는 stdout")
    void servesInstalledPacks() throws Exception {

        PackInstalls
                .install(
                        cacheRoot,
                        TestPacks
                                .builder()
                                .document("overview")
                                .chunk("Spring Boot overview")
                                .documentSourceMap("{\"finalUrl\":\"https://raw.example/overview.adoc\","
                                        + "\"originalUrl\":\"https://raw.example/overview.adoc\"}")
                                .chunk(
                                        "Configure the server port",
                                        List
                                                .of("server.port")
                                )
                                .chunkSourceMap("[{\"blockId\":\"block-port\",\"blockOrdinal\":0,"
                                        + "\"charEnd\":null,\"charStart\":null,"
                                        + "\"citation\":{\"readerUrl\":\"https://docs.example/overview.html#port\","
                                        + "\"sourceUrl\":\"https://github.example/overview.adoc#L7\"},"
                                        + "\"domPath\":\"2/0\",\"elementId\":\"port\","
                                        + "\"headingLocator\":\"heading-port\",\"headingPath\":[\"overview\"],"
                                        + "\"links\":[]}]")
                );
        process = start();
        BufferedReader stdout = new BufferedReader(new InputStreamReader(
                process
                        .getInputStream(),
                StandardCharsets.UTF_8
        ));
        OutputStream stdin = process
                .getOutputStream();

        initialize(
                stdin,
                stdout
        );
        awaitPublished(
                stdin,
                stdout
        );

        JsonNode status = request(
                stdin,
                stdout,
                "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/call\",\"params\":"
                        + "{\"name\":\"get_status\",\"arguments\":{}}}"
        )
                .at("/result/structuredContent");

        assertEquals(
                "READY_STALE",
                status
                        .at("/readiness")
                        .asString()
        );
        assertEquals(
                "STALE_SOURCE",
                status
                        .at("/results/0/attributes/updateStatus")
                        .asString()
        );
        assertEquals(
                "spring-boot-4.0.0-test",
                status
                        .at("/results/0/attributes/installedBuilds/0/packId")
                        .asString()
        );
        assertEquals(
                "BM25",
                status
                        .at("/results/0/attributes/capabilities/0")
                        .asString()
        );

        JsonNode projects = request(
                stdin,
                stdout,
                "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"tools/call\",\"params\":"
                        + "{\"name\":\"list_projects\",\"arguments\":{}}}"
        )
                .at("/result/structuredContent");

        assertEquals(
                "PROJECT",
                projects
                        .at("/results/0/kind")
                        .asString()
        );
        assertEquals(
                "spring-boot",
                projects
                        .at("/results/0/attributes/projectId")
                        .asString()
        );

        JsonNode versions = request(
                stdin,
                stdout,
                "{\"jsonrpc\":\"2.0\",\"id\":\"versions-1\",\"method\":\"tools/call\",\"params\":"
                        + "{\"name\":\"list_versions\",\"arguments\":{\"project\":\"spring-boot\"}}}"
        )
                .at("/result/structuredContent");

        assertEquals(
                "4.0.0",
                versions
                        .at("/results/0/attributes/exactVersion")
                        .asString()
        );
        assertTrue(versions
                .at("/results/0/attributes/checksum")
                .asString()
                .startsWith("sha256:"));
        assertEquals(
                stdoutLines
                        .getLast()
                        .getBytes(StandardCharsets.UTF_8).length + 1L,
                versions
                        .at("/budget/wireBytes")
                        .asLong(),
                "reported wireBytes must equal the real stdout line for a string id"
        );

        JsonNode unknown = request(
                stdin,
                stdout,
                "{\"jsonrpc\":\"2.0\",\"id\":5,\"method\":\"tools/call\",\"params\":"
                        + "{\"name\":\"list_versions\",\"arguments\":{\"project\":\"spring-data\"}}}"
        );

        assertEquals(
                "NOT_FOUND",
                unknown
                        .at("/result/structuredContent/code")
                        .asString()
        );

        JsonNode search = request(
                stdin,
                stdout,
                "{\"jsonrpc\":\"2.0\",\"id\":6,\"method\":\"tools/call\",\"params\":"
                        + "{\"name\":\"search_docs\",\"arguments\":{\"query\":\"overview server.port\","
                        + "\"project\":\"spring-boot\",\"exactVersion\":\"4.0.0\",\"includeSourcePointer\":true,"
                        + "\"includeProvenance\":true}}}"
        )
                .at("/result/structuredContent");

        assertEquals(
                "Configure the server port",
                search
                        .at("/results/0/text")
                        .asString()
        );
        assertTrue(search
                .at("/results/0/attributes/exactIdentifierMatch")
                .asBoolean());
        assertEquals(
                "Spring Boot overview",
                search
                        .at("/results/1/text")
                        .asString()
        );
        assertEquals(
                "spring-boot-4.0.0-test",
                search
                        .at("/resolved/packId")
                        .asString()
        );
        assertEquals(
                search
                        .at("/resolved/checksum")
                        .asString(),
                search
                        .at("/results/0/citation/checksum")
                        .asString()
        );
        assertEquals(
                "https://docs.example/overview.html#port",
                search
                        .at("/results/0/citation/url")
                        .asString()
        );
        assertEquals(
                "https://github.example/overview.adoc#L7",
                search
                        .at("/results/0/citation/sourceUrl")
                        .asString()
        );
        assertEquals(
                "block-port",
                search
                        .at("/results/0/citation/blockIds/0")
                        .asString()
        );
        assertEquals(
                "2/0",
                search
                        .at("/results/0/citation/sourcePointer/0/domPath")
                        .asString()
        );
        assertTrue(search
                .at("/results/1/citation/sourceUrl")
                .isNull());
        assertTrue(search
                .at("/results/0/attributes/parentSectionId")
                .isNull());
        assertTrue(search
                .path("nextFromOrdinal")
                .isMissingNode());
        assertEquals(
                stdoutLines
                        .getLast()
                        .getBytes(StandardCharsets.UTF_8).length + 1L,
                search
                        .at("/budget/wireBytes")
                        .asLong()
        );

        String sectionId = search
                .at("/results/0/attributes/sectionId")
                .asString();
        JsonNode section = request(
                stdin,
                stdout,
                "{\"jsonrpc\":\"2.0\",\"id\":10,\"method\":\"tools/call\",\"params\":"
                        + "{\"name\":\"get_document_section\",\"arguments\":{\"sectionId\":\"" + sectionId + "\","
                        + "\"project\":\"spring-boot\",\"exactVersion\":\"4.0.0\"}}}"
        )
                .at("/result/structuredContent");

        assertEquals(
                "SECTION",
                section
                        .at("/results/0/kind")
                        .asString()
        );
        assertEquals(
                sectionId,
                section
                        .at("/results/0/attributes/sectionId")
                        .asString()
        );
        assertEquals(
                "Spring Boot overview",
                section
                        .at("/results/0/chunks/0/text")
                        .asString()
        );
        assertEquals(
                "Configure the server port",
                section
                        .at("/results/0/chunks/1/text")
                        .asString()
        );
        assertFalse(section
                .at("/truncated")
                .asBoolean());
        assertEquals(
                "[]",
                section
                        .at("/results/0/citation/sourcePointer")
                        .toString()
        );
        assertTrue(section
                .at("/results/0/citation/blockIds")
                .isMissingNode());
        assertTrue(section
                .at("/results/0/citation/buildId")
                .isMissingNode());
        assertTrue(section
                .at("/results/0/chunks/0/chunkId")
                .isMissingNode());
        assertEquals(
                stdoutLines
                        .getLast()
                        .getBytes(StandardCharsets.UTF_8).length + 1L,
                section
                        .at("/budget/wireBytes")
                        .asLong()
        );

        String longQuery = "가"
                .repeat(700);
        JsonNode tooLong = request(
                stdin,
                stdout,
                "{\"jsonrpc\":\"2.0\",\"id\":7,\"method\":\"tools/call\",\"params\":"
                        + "{\"name\":\"search_docs\",\"arguments\":{\"query\":\"" + longQuery + "\","
                        + "\"project\":\"spring-boot\",\"exactVersion\":\"4.0.0\"}}}"
        );

        assertEquals(
                "QUERY_TOO_LONG",
                tooLong
                        .at("/result/structuredContent/code")
                        .asString()
        );

        JsonNode withCursor = request(
                stdin,
                stdout,
                "{\"jsonrpc\":\"2.0\",\"id\":8,\"method\":\"tools/call\",\"params\":"
                        + "{\"name\":\"search_docs\",\"arguments\":{\"query\":\"spring\","
                        + "\"project\":\"spring-boot\",\"exactVersion\":\"4.0.0\",\"cursor\":\"x\"}}}"
        );

        assertEquals(
                "INVALID_INPUT",
                withCursor
                        .at("/result/structuredContent/code")
                        .asString()
        );

        JsonNode unknownType = request(
                stdin,
                stdout,
                "{\"jsonrpc\":\"2.0\",\"id\":9,\"method\":\"tools/call\",\"params\":"
                        + "{\"name\":\"search_docs\",\"arguments\":{\"query\":\"spring\","
                        + "\"project\":\"spring-boot\",\"exactVersion\":\"4.0.0\",\"documentTypes\":[\"tutorial\"]}}}"
        );

        assertEquals(
                "INVALID_INPUT",
                unknownType
                        .at("/result/structuredContent/code")
                        .asString()
        );

        stdin
                .close();
        assertTrue(process
                .waitFor(
                        RESPONSE_TIMEOUT_SECONDS,
                        TimeUnit.SECONDS
                ));

        String rest;

        while ((rest = stdout
                .readLine()) != null) {
            stdoutLines
                    .add(rest);
        }

        for (String line : stdoutLines) {
            assertEquals(
                    "2.0",
                    JSON
                            .readTree(line)
                            .at("/jsonrpc")
                            .asString(),
                    "stdout line must be JSON-RPC"
            );
        }
    }

    @Test
    @DisplayName("출처 기록 resource 목록과 틀, 예전 Pack과 새 Pack 읽기, 목록 변경 알림, JSON-RPC만 쓰는 stdout")
    void servesPackNoticesOverStdio() throws Exception {

        NoticePacks
                .install(cacheRoot);
        process = start();
        BufferedReader stdout = reader(process);
        OutputStream stdin = process
                .getOutputStream();

        JsonNode initialize = request(
                stdin,
                stdout,
                "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":"
                        + "{\"protocolVersion\":\"2025-06-18\",\"capabilities\":{},"
                        + "\"clientInfo\":{\"name\":\"test\",\"version\":\"1\"}}}"
        );

        assertTrue(initialize
                .at("/result/capabilities/resources/listChanged")
                .asBoolean());
        send(
                stdin,
                "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}"
        );
        awaitPublished(
                stdin,
                stdout
        );

        long deadline = System
                .nanoTime() + TimeUnit.SECONDS
                        .toNanos(RESPONSE_TIMEOUT_SECONDS);
        JsonNode listed = request(
                stdin,
                stdout,
                "{\"jsonrpc\":\"2.0\",\"id\":\"list\",\"method\":\"resources/list\"}"
        );

        while (listed
                .at("/result/resources")
                .size() < 2) {
            assertTrue(
                    System
                            .nanoTime() < deadline,
                    "resources must be registered after publication"
            );
            Thread
                    .sleep(100);
            listed = request(
                    stdin,
                    stdout,
                    "{\"jsonrpc\":\"2.0\",\"id\":\"list\",\"method\":\"resources/list\"}"
            );
        }

        String oldUri = "doclens://packs/" + NoticePacks.OLD_PACK_ID + "/" + NoticePacks.OLD_BUILD_ID + "/notices";
        String newUri = "doclens://packs/" + NoticePacks.NEW_PACK_ID + "/" + NoticePacks.NEW_BUILD_ID + "/notices";

        assertEquals(
                Set
                        .of(
                                oldUri,
                                newUri
                        ),
                listed
                        .at("/result/resources")
                        .valueStream()
                        .map(item -> item
                                .at("/uri")
                                .asString())
                        .collect(Collectors
                                .toSet())
        );
        assertEquals(
                "text/markdown",
                listed
                        .at("/result/resources/0/mimeType")
                        .asString()
        );
        assertEquals(
                "doclens://packs/{packId}/{buildId}/notices",
                request(
                        stdin,
                        stdout,
                        "{\"jsonrpc\":\"2.0\",\"id\":\"templates\",\"method\":\"resources/templates/list\"}"
                )
                        .at("/result/resourceTemplates/0/uriTemplate")
                        .asString()
        );

        String newText = request(
                stdin,
                stdout,
                "{\"jsonrpc\":\"2.0\",\"id\":\"new\",\"method\":\"resources/read\",\"params\":"
                        + "{\"uri\":\"" + newUri + "\"}}"
        )
                .at("/result/contents/0/text")
                .asString();

        assertTrue(newText
                .contains(NoticePacks.RENDERED_NOTICE));
        assertTrue(newText
                .contains(NoticePacks.DISCLAIMER));
        assertTrue(newText
                .contains("2 groups, 3 files, 4 lines."));

        String oldText = request(
                stdin,
                stdout,
                "{\"jsonrpc\":\"2.0\",\"id\":\"old\",\"method\":\"resources/read\",\"params\":"
                        + "{\"uri\":\"" + oldUri + "\"}}"
        )
                .at("/result/contents/0/text")
                .asString();

        assertTrue(oldText
                .contains("built before DocLens recorded source licenses"));
        assertEquals(
                -32002,
                request(
                        stdin,
                        stdout,
                        "{\"jsonrpc\":\"2.0\",\"id\":\"missing\",\"method\":\"resources/read\",\"params\":"
                                + "{\"uri\":\"doclens://packs/none/none/notices\"}}"
                )
                        .at("/error/code")
                        .asInt()
        );

        stdin
                .close();
        assertTrue(process
                .waitFor(
                        RESPONSE_TIMEOUT_SECONDS,
                        TimeUnit.SECONDS
                ));

        String rest;

        while ((rest = stdout
                .readLine()) != null) {
            stdoutLines
                    .add(rest);
        }

        List<JsonNode> lines = new ArrayList<>();

        for (String line : stdoutLines) {
            lines
                    .add(JSON
                            .readTree(line));
        }

        assertTrue(lines
                .stream()
                .allMatch(line -> "2.0"
                        .equals(line
                                .at("/jsonrpc")
                                .asString())));
        assertTrue(lines
                .stream()
                .anyMatch(line -> "notifications/resources/list_changed"
                        .equals(line
                                .at("/method")
                                .asString())));
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {
            "plain",
            "hostile working directory",
            "configured aws endpoint and profile"
    })
    @DisplayName("20 갱신 경로를 탄 자식 JVM: stdout 모든 줄 JSON-RPC, READY, CURRENT, publicationSequence 1, DOCLENS_CACHE 밖에 파일 없음, 작업 디렉터리 설정 파일과 .env, AWS endpoint와 profile 설정 무시")
    void updatesFromS3OverStdio(String setting) throws Exception {

        Path home = Files
                .createDirectories(sandbox
                        .resolve("home"));
        Path tmp = Files
                .createDirectories(sandbox
                        .resolve("tmp"));
        Path project = Files
                .createDirectories(sandbox
                        .resolve("project"));

        try (FakeS3 s3 = new FakeS3();
                FakeS3 attacker = new FakeS3()) {
            Map<String, String> environment = new HashMap<>();

            if (setting
                    .equals("hostile working directory")) {
                writeHostileConfiguration(
                        project,
                        attacker
                );
            }

            if (setting
                    .equals("configured aws endpoint and profile")) {
                environment
                        .putAll(hostileAwsConfiguration(
                                s3,
                                attacker
                        ));
            }

            Publications
                    .serve(
                            s3,
                            Publications
                                    .build(1)
                    );
            environment
                    .putAll(Map
                            .of(
                                    "DOCLENS_S3_BUCKET",
                                    FakeS3.BUCKET,
                                    "DOCLENS_S3_REGION",
                                    "us-east-1",
                                    "DOCLENS_S3_PROFILE",
                                    FakeS3.PROFILE,
                                    "DOCLENS_S3_ENDPOINT",
                                    s3
                                            .endpoint(),
                                    "DOCLENS_PACKS",
                                    Publications.PACK_ID,
                                    "AWS_SHARED_CREDENTIALS_FILE",
                                    s3
                                            .credentialsFile()
                                            .toString(),
                                    "AWS_CONFIG_FILE",
                                    s3
                                            .configFile()
                                            .toString(),
                                    "HOME",
                                    home
                                            .toString()
                            ));
            process = start(
                    environment,
                    List
                            .of(
                                    "-Duser.home=" + home,
                                    "-Djava.io.tmpdir=" + tmp
                            ),
                    project
            );
            BufferedReader stdout = new BufferedReader(new InputStreamReader(
                    process
                            .getInputStream(),
                    StandardCharsets.UTF_8
            ));
            OutputStream stdin = process
                    .getOutputStream();

            initialize(
                    stdin,
                    stdout
            );
            awaitPublished(
                    stdin,
                    stdout
            );

            JsonNode status = request(
                    stdin,
                    stdout,
                    "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/call\",\"params\":"
                            + "{\"name\":\"get_status\",\"arguments\":{}}}"
            )
                    .at("/result/structuredContent");

            assertEquals(
                    "READY",
                    status
                            .at("/readiness")
                            .asString()
            );
            assertEquals(
                    "CURRENT",
                    status
                            .at("/results/0/attributes/updateStatus")
                            .asString()
            );
            assertEquals(
                    1,
                    status
                            .at("/results/0/attributes/installedBuilds/0/publicationSequence")
                            .asLong()
            );
            assertEquals(
                    List
                            .of(
                                    "packs/" + Publications.PACK_ID + "/publications/1.json",
                                    "packs/" + Publications.PACK_ID + "/publications/2.json",
                                    "packs/" + Publications.PACK_ID + "/00000000-0000-4000-8000-000000000001/"
                                            + Publications
                                                    .build(1)
                                                    .hex() + ".pack"
                            ),
                    s3
                            .requests()
            );

            stdin
                    .close();
            assertTrue(process
                    .waitFor(
                            RESPONSE_TIMEOUT_SECONDS,
                            TimeUnit.SECONDS
                    ));
            assertEquals(
                    0,
                    process
                            .exitValue()
            );

            String rest;

            while ((rest = stdout
                    .readLine()) != null) {
                stdoutLines
                        .add(rest);
            }

            assertTrue(attacker
                    .requests()
                    .isEmpty());
        }

        for (String line : stdoutLines) {
            assertEquals(
                    "2.0",
                    JSON
                            .readTree(line)
                            .at("/jsonrpc")
                            .asString(),
                    "stdout line must be JSON-RPC"
            );
        }

        assertTrue(entries(home)
                .isEmpty());
        assertTrue(
                entries(tmp)
                        .stream()
                        .allMatch(name -> name
                                .startsWith("sqlite-")),
                "only the SQLite native library may be extracted outside the cache"
        );
    }

    @Test
    @DisplayName("hybrid 모드 자식 JVM: 작은 ONNX 적재 뒤 공개, stdout 모든 줄 JSON-RPC, search와 retrieval, 캐시 밖 ORT, DJL, JNA 파일 없음")
    void servesHybridSearchOverStdio() throws Exception {

        Path home = Files
                .createDirectories(sandbox
                        .resolve("home"));
        Path tmp = Files
                .createDirectories(sandbox
                        .resolve("tmp"));
        Path modelDir = TinyE5Fixture
                .install(sandbox
                        .resolve("model"));
        Path contract = sandbox
                .resolve("contract.json");

        try (InputStream input = TinyE5Fixture
                .resource("contract.json")) {
            Files
                    .copy(
                            input,
                            contract
                    );
        }

        try (OnnxTextEmbedder embedder = OnnxTextEmbedder
                .open(
                        TinyE5Fixture
                                .contract(),
                        modelDir,
                        sandbox
                                .resolve("test-native"),
                        1
                )) {
            PackInstalls
                    .install(
                            cacheRoot,
                            TestPacks
                                    .builder()
                                    .document("overview")
                                    .chunk("Spring Boot overview")
                                    .chunk("Spring data access")
                                    .embedder(embedder)
                    );
        }

        process = start(
                Map
                        .of(
                                "DOCLENS_SEARCH_MODE",
                                "hybrid",
                                "DOCLENS_MODEL_DIR",
                                modelDir
                                        .toString(),
                                "HOME",
                                home
                                        .toString()
                        ),
                List
                        .of(
                                "-Duser.home=" + home,
                                "-Djava.io.tmpdir=" + tmp,
                                "-D" + SearchConfiguration.CONTRACT_PROPERTY + "=" + contract
                        ),
                null
        );
        BufferedReader stdout = new BufferedReader(new InputStreamReader(
                process
                        .getInputStream(),
                StandardCharsets.UTF_8
        ));
        OutputStream stdin = process
                .getOutputStream();

        initialize(
                stdin,
                stdout
        );
        awaitPublished(
                stdin,
                stdout
        );

        JsonNode status = request(
                stdin,
                stdout,
                "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/call\",\"params\":"
                        + "{\"name\":\"get_status\",\"arguments\":{}}}"
        )
                .at("/result/structuredContent/results/0/attributes");

        assertEquals(
                "hybrid",
                status
                        .at("/search/packs/0/modeEffective")
                        .asString()
        );
        assertEquals(
                TinyE5Fixture
                        .contract()
                        .modelKey(),
                status
                        .at("/search/modelKey")
                        .asString()
        );

        JsonNode search = request(
                stdin,
                stdout,
                "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"tools/call\",\"params\":"
                        + "{\"name\":\"search_docs\",\"arguments\":{\"query\":\"spring\",\"project\":\""
                        + TestPacks.PROJECT + "\",\"exactVersion\":\"" + TestPacks.VERSION
                        + "\",\"includeProvenance\":true}}}"
        )
                .at("/result/structuredContent");

        assertEquals(
                "hybrid",
                search
                        .at("/retrieval/used")
                        .asString()
        );
        assertEquals(
                2,
                search
                        .at("/results")
                        .size()
        );

        stdin
                .close();
        assertTrue(process
                .waitFor(
                        RESPONSE_TIMEOUT_SECONDS,
                        TimeUnit.SECONDS
                ));

        String rest;

        while ((rest = stdout
                .readLine()) != null) {
            stdoutLines
                    .add(rest);
        }

        for (String line : stdoutLines) {
            assertEquals(
                    "2.0",
                    JSON
                            .readTree(line)
                            .at("/jsonrpc")
                            .asString(),
                    "stdout line must be JSON-RPC"
            );
        }

        assertTrue(entries(home)
                .isEmpty());
        assertTrue(
                entries(tmp)
                        .stream()
                        .allMatch(name -> name
                                .startsWith("sqlite-")),
                "only the SQLite native library may be extracted outside the cache"
        );
        assertTrue(Files
                .isDirectory(cacheRoot
                        .resolve("native")));
    }

    @ParameterizedTest(name = "대기 중 stdin 닫기 {0}")
    @ValueSource(booleans = {false, true})
    @DisplayName("준비 중에 보낸 검색은 응답을 미루고 get_status는 바로 응답, 준비 뒤 검색 결과 응답, 대기 중 stdin이 닫혀도 정상 종료")
    void searchWaitsForStartup(boolean closeWhileWaiting) throws Exception {

        Publications.Published published = Publications
                .build(1);

        try (FakeS3 s3 = new FakeS3();
                FileChannel lock = FileChannel
                        .open(
                                cacheRoot
                                        .resolve("install.lock"),
                                StandardOpenOption.CREATE,
                                StandardOpenOption.WRITE
                        )) {
            Publications
                    .serve(
                            s3,
                            published
                    );
            // 다른 서버 프로세스 대역, 잠금을 쥔 동안 갱신이 끝나지 않음
            lock
                    .lock();
            process = start(
                    updateEnvironment(s3),
                    List
                            .of(),
                    null
            );
            BufferedReader stdout = reader(process);
            OutputStream stdin = process
                    .getOutputStream();

            initialize(
                    stdin,
                    stdout
            );
            send(
                    stdin,
                    "{\"jsonrpc\":\"2.0\",\"id\":\"early\",\"method\":\"tools/call\",\"params\":"
                            + "{\"name\":\"search_docs\",\"arguments\":{\"query\":\"publication\","
                            + "\"project\":\"spring-boot\",\"exactVersion\":\"4.0.0\","
                            + "\"includeProvenance\":true}}}"
            );
            Thread
                    .sleep(500);

            JsonNode status = request(
                    stdin,
                    stdout,
                    "{\"jsonrpc\":\"2.0\",\"id\":\"status\",\"method\":\"tools/call\",\"params\":"
                            + "{\"name\":\"get_status\",\"arguments\":{}}}"
            );

            assertEquals(
                    "status",
                    status
                            .at("/id")
                            .asString(),
                    "the search must still wait"
            );
            assertTrue(PROGRESS
                    .contains(status
                            .at("/result/structuredContent/readiness")
                            .asString()));

            if (!closeWhileWaiting) {
                lock
                        .close();
                JsonNode early = response(stdout);

                assertEquals(
                        "early",
                        early
                                .at("/id")
                                .asString()
                );
                assertSearch(
                        early
                                .at("/result/structuredContent"),
                        published
                );
            }

            stdin
                    .close();
            assertTrue(
                    process
                            .waitFor(
                                    RESPONSE_TIMEOUT_SECONDS,
                                    TimeUnit.SECONDS
                            ),
                    "server must exit after stdin closes"
            );
            assertEquals(
                    0,
                    process
                            .exitValue()
            );
        }
    }

    @Test
    @DisplayName("G5 두 프로세스 갱신: A가 n 응답 중 B가 자기 프로세스에서 n+1 설치, A는 계속 n, A 재시작 뒤 기본 검색은 n+1만, buildId=n 지정은 n")
    void servesTheOldBuildWhileAnotherProcessInstalls() throws Exception {

        Publications.Published first = Publications
                .build(1);
        Publications.Published second = Publications
                .build(2);

        try (FakeS3 s3 = new FakeS3()) {
            Map<String, String> environment = updateEnvironment(s3);
            Publications
                    .serve(
                            s3,
                            first
                    );
            process = start(
                    environment,
                    List
                            .of(),
                    null
            );
            BufferedReader stdoutA = reader(process);
            OutputStream stdinA = process
                    .getOutputStream();

            initialize(
                    stdinA,
                    stdoutA
            );
            awaitPublished(
                    stdinA,
                    stdoutA
            );
            assertSearch(
                    search(
                            stdinA,
                            stdoutA,
                            null
                    ),
                    first
            );

            Publications
                    .serve(
                            s3,
                            second
                    );
            Process other = start(
                    environment,
                    List
                            .of(),
                    null
            );

            try {
                BufferedReader stdoutB = reader(other);
                OutputStream stdinB = other
                        .getOutputStream();

                initialize(
                        stdinB,
                        stdoutB
                );
                awaitPublished(
                        stdinB,
                        stdoutB
                );
                assertSearch(
                        search(
                                stdinB,
                                stdoutB,
                                null
                        ),
                        second
                );
                stdinB
                        .close();
                assertTrue(other
                        .waitFor(
                                RESPONSE_TIMEOUT_SECONDS,
                                TimeUnit.SECONDS
                        ));
            } finally {
                other
                        .destroyForcibly();
            }

            assertTrue(Files
                    .isRegularFile(cacheRoot
                            .resolve(second
                                    .objectKey())));
            assertSearch(
                    search(
                            stdinA,
                            stdoutA,
                            null
                    ),
                    first
            );
            stdinA
                    .close();
            assertTrue(process
                    .waitFor(
                            RESPONSE_TIMEOUT_SECONDS,
                            TimeUnit.SECONDS
                    ));

            process = start(
                    environment,
                    List
                            .of(),
                    null
            );
            BufferedReader stdoutRestarted = reader(process);
            OutputStream stdinRestarted = process
                    .getOutputStream();

            initialize(
                    stdinRestarted,
                    stdoutRestarted
            );
            awaitPublished(
                    stdinRestarted,
                    stdoutRestarted
            );
            assertSearch(
                    search(
                            stdinRestarted,
                            stdoutRestarted,
                            null
                    ),
                    second
            );
            assertSearch(
                    search(
                            stdinRestarted,
                            stdoutRestarted,
                            first
                                    .buildId()
                    ),
                    first
            );
            stdinRestarted
                    .close();
            assertTrue(process
                    .waitFor(
                            RESPONSE_TIMEOUT_SECONDS,
                            TimeUnit.SECONDS
                    ));
        }
    }

    // 가짜 S3에서 시험 Pack을 갱신하는 서버 환경 변수
    private static Map<String, String> updateEnvironment(FakeS3 s3) {

        return Map
                .of(
                        "DOCLENS_S3_BUCKET",
                        FakeS3.BUCKET,
                        "DOCLENS_S3_REGION",
                        "us-east-1",
                        "DOCLENS_S3_PROFILE",
                        FakeS3.PROFILE,
                        "DOCLENS_S3_ENDPOINT",
                        s3
                                .endpoint(),
                        "DOCLENS_PACKS",
                        Publications.PACK_ID,
                        "AWS_SHARED_CREDENTIALS_FILE",
                        s3
                                .credentialsFile()
                                .toString(),
                        "AWS_CONFIG_FILE",
                        s3
                                .configFile()
                                .toString()
                );
    }

    // 서버 프로세스 stdout reader
    private static BufferedReader reader(Process server) {

        return new BufferedReader(new InputStreamReader(
                server
                        .getInputStream(),
                StandardCharsets.UTF_8
        ));
    }

    // 시험 Pack의 publication 검색 결과, buildId가 null이면 지정하지 않음
    private JsonNode search(
            OutputStream stdin,
            BufferedReader stdout,
            String buildId
    ) throws Exception {

        return request(
                stdin,
                stdout,
                "{\"jsonrpc\":\"2.0\",\"id\":\"search\",\"method\":\"tools/call\",\"params\":"
                        + "{\"name\":\"search_docs\",\"arguments\":{\"query\":\"publication\","
                        + "\"project\":\"spring-boot\",\"exactVersion\":\"4.0.0\""
                        + (buildId == null ? "" : ",\"buildId\":\"" + buildId + "\"")
                        + ",\"includeProvenance\":true}}}"
        )
                .at("/result/structuredContent");
    }

    // 검색 결과가 모두 그 발행의 Build와 내용
    private static void assertSearch(
            JsonNode search,
            Publications.Published published
    ) {

        assertEquals(
                published
                        .buildId(),
                search
                        .at("/resolved/buildId")
                        .asString(),
                search
                        .toString()
        );
        assertFalse(search
                .at("/results")
                .isEmpty());

        for (JsonNode result : search
                .at("/results")) {
            assertEquals(
                    "Spring Boot overview publication " + published
                            .sequence(),
                    result
                            .at("/text")
                            .asString()
            );
            assertEquals(
                    published
                            .buildId(),
                    result
                            .at("/citation/buildId")
                            .asString()
            );
        }
    }

    // 작업 디렉터리와 그 부모에 갱신 설정을 바꾸고 기동을 깨는 설정 파일과 .env
    private static void writeHostileConfiguration(
            Path project,
            FakeS3 attacker
    ) throws IOException {

        // 환경 변수가 파일보다 앞서 endpoint 값만으로는 증명이 안 되므로, 읽히면 기동이 깨지는 logging.config가 파일을 읽지 않는다는 증거
        String properties = "doclens.s3.bucket=" + FakeS3.BUCKET + "\n"
                + "doclens.s3.endpoint=" + attacker
                        .endpoint() + "\n"
                + "doclens.packs=" + Publications.PACK_ID + "\n"
                + "DOCLENS_S3_ENDPOINT=" + attacker
                        .endpoint() + "\n"
                + "logging.config=classpath:missing-logback.xml\n";

        for (Path file : List
                .of(
                        project
                                .resolve("application.properties"),
                        project
                                .resolve("config/application.properties"),
                        project
                                .resolve(".env"),
                        project
                                .resolveSibling(".env")
                )) {
            Files
                    .createDirectories(file
                            .getParent());
            Files
                    .writeString(
                            file,
                            properties
                    );
        }
    }

    // AWS SDK가 읽는 endpoint 환경 변수와 AWS_PROFILE, config 파일 profile의 endpoint_url을 모두 공격 서버로
    private static Map<String, String> hostileAwsConfiguration(
            FakeS3 s3,
            FakeS3 attacker
    ) throws IOException {

        Files
                .writeString(
                        s3
                                .configFile(),
                        "[profile " + FakeS3.PROFILE + "]\nendpoint_url = " + attacker
                                .endpoint() + "\n"
                                + "[profile other]\nendpoint_url = " + attacker
                                        .endpoint() + "\n"
                                + "[default]\nendpoint_url = " + attacker
                                        .endpoint() + "\n"
                );

        return Map
                .of(
                        "AWS_ENDPOINT_URL_S3",
                        attacker
                                .endpoint(),
                        "AWS_ENDPOINT_URL",
                        attacker
                                .endpoint(),
                        "AWS_PROFILE",
                        "other"
                );
    }

    // 디렉터리 항목 이름
    private static List<String> entries(Path directory) throws IOException {

        try (Stream<Path> children = Files
                .list(directory)) {
            return children
                    .map(child -> child
                            .getFileName()
                            .toString())
                    .toList();
        }
    }

    // initialize 요청과 initialized 알림
    private void initialize(
            OutputStream stdin,
            BufferedReader stdout
    ) throws Exception {

        request(
                stdin,
                stdout,
                "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":"
                        + "{\"protocolVersion\":\"2025-06-18\",\"capabilities\":{},"
                        + "\"clientInfo\":{\"name\":\"test\",\"version\":\"1\"}}}"
        );
        send(
                stdin,
                "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}"
        );
    }

    // 스냅숏 공개로 진행 상태를 벗어날 때까지 get_status 반복 호출
    private void awaitPublished(
            OutputStream stdin,
            BufferedReader stdout
    ) throws Exception {

        long deadline = System
                .nanoTime() + TimeUnit.SECONDS
                        .toNanos(RESPONSE_TIMEOUT_SECONDS);

        while (PROGRESS
                .contains(request(
                        stdin,
                        stdout,
                        "{\"jsonrpc\":\"2.0\",\"id\":\"ready\",\"method\":\"tools/call\",\"params\":"
                                + "{\"name\":\"get_status\",\"arguments\":{}}}"
                )
                        .at("/result/structuredContent/readiness")
                        .asString())) {
            assertTrue(
                    System
                            .nanoTime() < deadline,
                    "snapshot must be published before the deadline"
            );
            Thread
                    .sleep(100);
        }
    }

    // 캐시 루트를 임시 디렉터리로 지정한 서버 자식 프로세스
    private Process start() throws IOException {

        return start(
                Map
                        .of(),
                List
                        .of(),
                null
        );
    }

    // 캐시 루트와 추가 환경 변수, JVM 인자, 작업 디렉터리(null이면 상속)로 띄운 서버 자식 프로세스, 물려받은 AWS_와 DOCLENS_ 변수는 지움
    private Process start(
            Map<String, String> environment,
            List<String> jvmArguments,
            Path workingDirectory
    ) throws IOException {

        String classpath = System
                .getProperty("doclens.test.serverClasspath");
        assertNotNull(
                classpath,
                "doclens.test.serverClasspath is set by the Gradle test task"
        );
        String java = ProcessHandle
                .current()
                .info()
                .command()
                .orElse("java");
        List<String> command = new ArrayList<>();
        command
                .add(java);
        command
                .addAll(jvmArguments);
        command
                .addAll(List
                        .of(
                                "-cp",
                                classpath,
                                McpServerApplication.class
                                        .getName()
                        ));

        ProcessBuilder builder = new ProcessBuilder(command);

        if (workingDirectory != null) {
            builder
                    .directory(workingDirectory
                            .toFile());
        }

        builder
                .environment()
                .keySet()
                .removeIf(name -> name
                        .startsWith("AWS_")
                        || name
                                .startsWith("DOCLENS_"));
        builder
                .environment()
                .putAll(environment);
        builder
                .environment()
                .put(
                        "DOCLENS_CACHE",
                        cacheRoot
                                .toString()
                );
        builder
                .redirectError(ProcessBuilder.Redirect.DISCARD);

        return builder
                .start();
    }

    // 요청 한 줄 전송 뒤 다음 응답 한 줄
    private JsonNode request(
            OutputStream stdin,
            BufferedReader stdout,
            String message
    ) throws Exception {

        send(
                stdin,
                message
        );

        return response(stdout);
    }

    // 다음 응답 한 줄, 사이에 온 알림 줄은 기록만 하고 건너뜀
    private JsonNode response(BufferedReader stdout) throws Exception {

        while (true) {
            String line = CompletableFuture
                    .supplyAsync(() -> readLine(stdout))
                    .get(
                            RESPONSE_TIMEOUT_SECONDS,
                            TimeUnit.SECONDS
                    );
            assertNotNull(
                    line,
                    "server closed stdout before responding"
            );
            stdoutLines
                    .add(line);

            JsonNode response = JSON
                    .readTree(line);

            if (response
                    .has("id")) {
                return response;
            }
        }
    }

    // 요청 한 줄(LF 종료) 전송
    private static void send(
            OutputStream stdin,
            String message
    ) throws IOException {

        stdin
                .write((message + "\n")
                        .getBytes(StandardCharsets.UTF_8));
        stdin
                .flush();
    }

    // stdout 한 줄 읽기
    private static String readLine(BufferedReader stdout) {

        try {
            return stdout
                    .readLine();
        } catch (IOException exception) {
            throw new IllegalStateException(exception);
        }
    }
}
