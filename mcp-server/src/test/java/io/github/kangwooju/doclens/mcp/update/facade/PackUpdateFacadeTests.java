package io.github.kangwooju.doclens.mcp.update.facade;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import io.github.kangwooju.doclens.core.pack.fixture.TestPacks;
import io.github.kangwooju.doclens.core.pack.support.PackFiles;
import io.github.kangwooju.doclens.mcp.global.cache.CacheDirectory;
import io.github.kangwooju.doclens.mcp.global.response.exception.ToolFailureException;
import io.github.kangwooju.doclens.mcp.global.response.type.Readiness;
import io.github.kangwooju.doclens.mcp.global.response.type.ToolErrorCode;
import io.github.kangwooju.doclens.mcp.global.response.type.UpdateStatus;
import io.github.kangwooju.doclens.mcp.pack.PackInstalls;
import io.github.kangwooju.doclens.mcp.pack.dto.InstalledPack;
import io.github.kangwooju.doclens.mcp.pack.policy.VersionOrderPolicy;
import io.github.kangwooju.doclens.mcp.pack.service.InstalledPackService;
import io.github.kangwooju.doclens.mcp.pack.store.InstalledPackStore;
import io.github.kangwooju.doclens.mcp.pack.store.InstalledPackStore.PackSnapshot;
import io.github.kangwooju.doclens.mcp.search.SearchFixtures;
import io.github.kangwooju.doclens.mcp.search.dto.SearchRequest;
import io.github.kangwooju.doclens.mcp.update.FakeS3;
import io.github.kangwooju.doclens.mcp.update.LockHolder;
import io.github.kangwooju.doclens.mcp.update.Publications;
import io.github.kangwooju.doclens.mcp.update.Publications.Published;
import io.github.kangwooju.doclens.mcp.update.UpdateRig;
import io.github.kangwooju.doclens.mcp.update.dto.UpdateProperties;
import io.github.kangwooju.doclens.mcp.update.store.PackInstallStore;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 가짜 S3를 상대로 한 시작 시 Pack 갱신 시험 */
@DisplayName("Pack 갱신 Facade")
class PackUpdateFacadeTests {

    private static final JsonMapper JSON = JsonMapper
            .builder()
            .build();

    private static final Duration TIMEOUT = Duration
            .ofSeconds(10);

    private static final String PACK_ID = Publications.PACK_ID;

    // 긴 본문 시험에서 sizeBytes가 읽기 버퍼(64 KiB)보다 커지도록 더하는 bytes
    private static final int LONG_BODY_EXTRA = 70_000;

    @TempDir
    Path root;

    private Path cacheRoot;

    private FakeS3 s3;

    // 시험마다 새 가짜 S3와 root/cache 캐시 루트
    @BeforeEach
    void start() throws IOException {

        cacheRoot = root
                .resolve("cache");
        Files
                .createDirectories(cacheRoot);
        s3 = new FakeS3();
    }

    // 가짜 S3 종료
    @AfterEach
    void stop() {

        s3
                .close();
    }

    @Test
    @DisplayName("갱신 꺼짐: 로컬 훑기 뒤 스냅숏 한 번 공개, READY_STALE, STALE_SOURCE, S3 요청 없음")
    void scansAndPublishesWithoutBucket() {

        PackInstalls
                .install(
                        cacheRoot,
                        TestPacks
                                .builder()
                                .document("overview")
                                .chunk("Spring Boot overview")
                );

        try (UpdateRig rig = new UpdateRig(
                cacheRoot,
                disabled()
        )) {
            assertFalse(rig
                    .service()
                    .published());

            rig
                    .update();

            assertTrue(rig
                    .service()
                    .published());
            assertEquals(
                    1,
                    rig
                            .service()
                            .installed()
                            .size()
            );
            assertState(
                    rig,
                    Readiness.READY_STALE,
                    UpdateStatus.STALE_SOURCE
            );
        }

        assertTrue(s3
                .requests()
                .isEmpty());
        assertFalse(Files
                .exists(cacheRoot
                        .resolve("update-state.json")));
    }

    @Test
    @DisplayName("훑기 실패 시 빈 스냅숏 공개와 NOT_READY")
    void publishesEmptySnapshotWhenScanFails() {

        InstalledPackStore failing = new InstalledPackStore(
                new CacheDirectory(cacheRoot),
                PackInstalls.DEV
        ) {

            /** 늘 실패하는 훑기 대역 */
            @Override
            public PackSnapshot scan() {

                throw new IllegalStateException("scan failed");
            }
        };

        try (UpdateRig rig = new UpdateRig(
                cacheRoot,
                disabled(),
                null,
                new InstalledPackService(
                        failing,
                        new VersionOrderPolicy()
                )
        )) {
            rig
                    .update();

            assertTrue(rig
                    .service()
                    .published());
            assertEquals(
                    Readiness.NOT_READY,
                    rig
                            .service()
                            .readiness()
            );
            assertTrue(rig
                    .service()
                    .installed()
                    .isEmpty());
        }
    }

    @Test
    @DisplayName("1 같은 Build: 다운로드 없이 GET n, n+1 두 번, READY, CURRENT, 시도와 확인 시각 기록")
    void keepsTheSameBuild() {

        Published first = Publications
                .build(1);
        Publications
                .install(
                        cacheRoot,
                        first
                );
        Publications
                .serve(
                        s3,
                        first
                );

        try (UpdateRig rig = rig()) {
            rig
                    .update();

            assertEquals(
                    List
                            .of(
                                    manifestKey(1),
                                    manifestKey(2)
                            ),
                    s3
                            .requests()
            );
            assertState(
                    rig,
                    Readiness.READY,
                    UpdateStatus.CURRENT
            );
            assertNotNull(rig
                    .service()
                    .lastAttemptedAt(rig
                            .service()
                            .current()));
            assertNotNull(rig
                    .service()
                    .lastConfirmedAt(PACK_ID));
        }

        assertEquals(
                "CURRENT",
                JSON
                        .readTree(read(cacheRoot
                                .resolve("update-state.json")))
                        .at("/packs/" + PACK_ID + "/updateStatus")
                        .asString()
        );
    }

    @Test
    @DisplayName("2 새 Build: 설치 뒤 선택이 n+1, publicationSequence n+1, 옛 Build 디렉터리 유지")
    void installsTheNextBuild() {

        Published first = Publications
                .build(1);
        Published second = Publications
                .build(2);
        Path old = Publications
                .install(
                        cacheRoot,
                        first
                );
        Publications
                .serve(
                        s3,
                        first
                );
        Publications
                .serve(
                        s3,
                        second
                );

        try (UpdateRig rig = rig()) {
            rig
                    .update();

            assertEquals(
                    2L,
                    selected(rig)
                            .publicationSequence()
            );
            assertEquals(
                    second
                            .buildId(),
                    selected(rig)
                            .buildId()
            );
            assertState(
                    rig,
                    Readiness.READY,
                    UpdateStatus.CURRENT
            );
        }

        assertTrue(Files
                .isRegularFile(old));
        assertArrayEquals(
                second
                        .manifestBytes(),
                read(cacheRoot
                        .resolve(second
                                .objectKey())
                        .resolveSibling("publication.json"))
        );
        assertNoTemporaryFiles();
    }

    @Test
    @DisplayName("2 새 Build 설치 경로: 받은 파일의 sha256과 서버 버전 검증 기록 쓰기")
    void writesValidationRecordOnInstall() {

        Published first = Publications
                .build(1);
        Publications
                .serve(
                        s3,
                        first
                );

        // 훑기는 개발 빌드라 기록을 쓰지 않음, 기록이 있으면 설치 경로가 쓴 것
        try (UpdateRig rig = new UpdateRig(
                cacheRoot,
                UpdateRig
                        .properties(
                                s3,
                                TIMEOUT,
                                PACK_ID
                        ),
                null,
                new InstalledPackService(
                        new InstalledPackStore(
                                new CacheDirectory(cacheRoot),
                                PackInstalls.DEV
                        ),
                        new VersionOrderPolicy()
                )
        )) {
            rig
                    .update();

            assertState(
                    rig,
                    Readiness.READY,
                    UpdateStatus.CURRENT
            );
        }

        JsonNode record = JSON
                .readTree(read(cacheRoot
                        .resolve(first
                                .objectKey())
                        .resolveSibling("validated.json")));

        assertEquals(
                first
                        .checksum(),
                record
                        .path("checksum")
                        .asString()
        );
        assertEquals(
                PackInstalls.RELEASE
                        .programVersion(),
                record
                        .path("validatorVersion")
                        .asString()
        );
        assertNoTemporaryFiles();
    }

    @Test
    @DisplayName("3 여러 번호 밀림(n+1부터 n+3): n+3 하나만 설치")
    void installsOnlyTheLatestOfSeveral() {

        Publications
                .install(
                        cacheRoot,
                        Publications
                                .build(1)
                );
        Published fourth = Publications
                .build(4);

        for (long sequence = 1; sequence <= 4; sequence++) {
            Publications
                    .serve(
                            s3,
                            Publications
                                    .build(sequence)
                    );
        }

        try (UpdateRig rig = rig()) {
            rig
                    .update();

            assertEquals(
                    List
                            .of(fourth
                                    .objectKey()),
                    packRequests()
            );
            assertEquals(
                    4L,
                    selected(rig)
                            .publicationSequence()
            );
        }
    }

    @Test
    @DisplayName("4 최신 Build의 .pack 손상: n이 한 단계 낮아지고 같은 번호를 다시 찾아 원자 교체, READY, CURRENT")
    void replacesACorruptLatestPack() throws IOException {

        Published first = Publications
                .build(1);
        Published second = Publications
                .build(2);
        Publications
                .install(
                        cacheRoot,
                        first
                );
        Path corrupt = Publications
                .install(
                        cacheRoot,
                        second
                );
        Files
                .write(
                        corrupt,
                        "not a pack"
                                .getBytes(StandardCharsets.UTF_8)
                );
        Publications
                .serve(
                        s3,
                        first
                );
        Publications
                .serve(
                        s3,
                        second
                );

        try (UpdateRig rig = rig()) {
            rig
                    .update();

            assertEquals(
                    List
                            .of(
                                    manifestKey(1),
                                    manifestKey(2),
                                    manifestKey(3),
                                    second
                                            .objectKey()
                            ),
                    s3
                            .requests()
            );
            assertState(
                    rig,
                    Readiness.READY,
                    UpdateStatus.CURRENT
            );
            assertEquals(
                    2L,
                    selected(rig)
                            .publicationSequence()
            );
        }

        assertEquals(
                second
                        .checksum(),
                PackFiles
                        .sha256(corrupt)
        );
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource({
            "checksum,CHECKSUM_MISMATCH",
            "short body,SIZE_MISMATCH",
            "long body,TOO_LARGE"
    })
    @DisplayName("5 checksum, 크기 불일치, sizeBytes보다 긴 본문: 설치 안 함, Build 디렉터리도 만들지 않음, 기존 선택 유지, 임시 파일 없음, UPDATE_FAILED")
    void refusesAMismatchedDownload(
            String mismatch,
            String errorCode
    ) {

        Published first = Publications
                .build(1);
        Published second = Publications
                .build(2);
        Published served = switch (mismatch) {
            case "checksum" -> second
                    .with(
                            "checksum",
                            "sha256:" + "0"
                                    .repeat(64)
                    )
                    .with(
                            "objectKey",
                            "packs/" + PACK_ID + "/" + second
                                    .buildId() + "/" + "0"
                                            .repeat(64) + ".pack"
                    );
            case "short body" -> second
                    .with(
                            "sizeBytes",
                            second
                                    .pack().length + 10
                    );
            default -> second
                    .with(
                            "sizeBytes",
                            second
                                    .pack().length + LONG_BODY_EXTRA
                    );
        };
        byte[] body = mismatch
                .equals("long body")
                        ? Arrays
                                .copyOf(
                                        second
                                                .pack(),
                                        second
                                                .pack().length + 2 * LONG_BODY_EXTRA
                                )
                        : second
                                .pack();
        Publications
                .install(
                        cacheRoot,
                        first
                );
        Publications
                .serve(
                        s3,
                        first
                );
        s3
                .object(
                        served
                                .manifestKey(),
                        served
                                .manifestBytes()
                );
        s3
                .object(
                        JSON
                                .readTree(served
                                        .manifestBytes())
                                .at("/objectKey")
                                .asString(),
                        body
                );

        assertFailedWithFirstKept(errorCode);
        assertFalse(Files
                .exists(cacheRoot
                        .resolve(second
                                .objectKey())
                        .getParent()));
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {
            "broken json",
            "schemaVersion 2",
            "other packId",
            "embedding",
            "sizeBytes over limit",
            "exactVersion shape"
    })
    @DisplayName("6 깨진 JSON, schemaVersion 2, 다른 packId, embedding 있음, sizeBytes 상한 초과, exactVersion 모양 틀림: 설치 안 함, UPDATE_FAILED")
    void refusesAnInvalidManifest(String invalid) {

        Published first = Publications
                .build(1);
        Published second = Publications
                .build(2);
        byte[] manifest = switch (invalid) {
            case "broken json" -> "{not json"
                    .getBytes(StandardCharsets.UTF_8);
            case "schemaVersion 2" -> second
                    .with(
                            "schemaVersion",
                            2
                    )
                    .manifestBytes();
            case "other packId" -> second
                    .with(
                            "packId",
                            "spring-boot-9.9.9"
                    )
                    .manifestBytes();
            case "embedding" -> second
                    .with(
                            "embedding",
                            Map
                                    .of(
                                            "modelKey",
                                            "model",
                                            "dimension",
                                            384,
                                            "encoding",
                                            "float32-le"
                                    )
                    )
                    .manifestBytes();
            case "exactVersion shape" -> second
                    .with(
                            "exactVersion",
                            "boot-4.0.0"
                    )
                    .manifestBytes();
            default -> second
                    .with(
                            "sizeBytes",
                            536_870_913L
                    )
                    .manifestBytes();
        };
        Publications
                .install(
                        cacheRoot,
                        first
                );
        Publications
                .serve(
                        s3,
                        first
                );
        s3
                .object(
                        second
                                .manifestKey(),
                        manifest
                );
        s3
                .object(
                        second
                                .objectKey(),
                        second
                                .pack()
                );

        assertFailedWithFirstKept("MANIFEST_INVALID");
        assertTrue(packRequests()
                .isEmpty());
    }

    @Test
    @DisplayName("6 모르는 필드만 더한 manifest는 정상 설치")
    void ignoresUnknownManifestFields() {

        Published first = Publications
                .build(1);
        Publications
                .install(
                        cacheRoot,
                        first
                );
        Publications
                .serve(
                        s3,
                        first
                );
        Publications
                .serve(
                        s3,
                        Publications
                                .build(2)
                                .with(
                                        "futureField",
                                        "ignored"
                                )
                );

        try (UpdateRig rig = rig()) {
            rig
                    .update();

            assertState(
                    rig,
                    Readiness.READY,
                    UpdateStatus.CURRENT
            );
            assertEquals(
                    2L,
                    selected(rig)
                            .publicationSequence()
            );
        }
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {
            "../x",
            "spring-boot-4.0"
    })
    @DisplayName("7 packId ../x, 버전 모양 틀림: 경로를 만들기 전에 거부, S3 요청 없음, 캐시 밖 파일 없음")
    void refusesAnInvalidPackId(String packId) {

        try (UpdateRig rig = rig(packId)) {
            rig
                    .update();

            assertState(
                    rig,
                    Readiness.NOT_READY,
                    UpdateStatus.UPDATE_FAILED
            );
        }

        assertTrue(s3
                .requests()
                .isEmpty());
        assertEquals(
                "INVALID_PACK_ID",
                errorCode(packId)
        );
        assertOnlyCacheUnderRoot();
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {
            "buildId",
            "objectKey"
    })
    @DisplayName("7 buildId가 UUID 아님, objectKey가 다른 디렉터리: 경로를 만들기 전에 거부, 캐시 밖 파일 없음")
    void refusesManifestPaths(String field) {

        Published first = Publications
                .build(1);
        Published served = field
                .equals("buildId")
                        ? first
                                .with(
                                        "buildId",
                                        "../../escaped"
                                )
                                .with(
                                        "objectKey",
                                        "packs/" + PACK_ID + "/../../escaped/" + first
                                                .hex() + ".pack"
                                )
                        : first
                                .with(
                                        "objectKey",
                                        "packs/other-1.0.0/" + first
                                                .buildId() + "/" + first
                                                        .hex() + ".pack"
                                );
        s3
                .object(
                        served
                                .manifestKey(),
                        served
                                .manifestBytes()
                );

        try (UpdateRig rig = rig(PACK_ID)) {
            rig
                    .update();

            assertState(
                    rig,
                    Readiness.NOT_READY,
                    UpdateStatus.UPDATE_FAILED
            );
        }

        assertEquals(
                "MANIFEST_INVALID",
                errorCode(PACK_ID)
        );
        assertTrue(packRequests()
                .isEmpty());
        assertOnlyCacheUnderRoot();
    }

    @Test
    @DisplayName("7 packs/<packId>가 심볼릭 링크: 쓰기 거부, 링크 대상에 파일 없음")
    void refusesASymbolicPackDirectory() throws IOException {

        Path outside = Files
                .createDirectories(root
                        .resolve("outside"));
        Files
                .createDirectories(cacheRoot
                        .resolve("packs"));
        Files
                .createSymbolicLink(
                        cacheRoot
                                .resolve("packs")
                                .resolve(PACK_ID),
                        outside
                );
        Publications
                .serve(
                        s3,
                        Publications
                                .build(1)
                );

        try (UpdateRig rig = rig(PACK_ID)) {
            rig
                    .update();

            assertState(
                    rig,
                    Readiness.NOT_READY,
                    UpdateStatus.UPDATE_FAILED
            );
        }

        assertEquals(
                "PATH_REFUSED",
                errorCode(PACK_ID)
        );
        assertTrue(list(outside)
                .isEmpty());
        assertNoTemporaryFiles();
    }

    @Test
    @DisplayName("7 tmp가 심볼릭 링크: update-state.json 쓰기도 거부, 링크 대상에 파일 없음")
    void refusesASymbolicTempDirectoryForTheState() throws IOException {

        Published first = Publications
                .build(1);
        Publications
                .install(
                        cacheRoot,
                        first
                );
        Publications
                .serve(
                        s3,
                        first
                );
        Path outside = Files
                .createDirectories(root
                        .resolve("outside"));
        Files
                .createSymbolicLink(
                        cacheRoot
                                .resolve("tmp"),
                        outside
                );

        try (UpdateRig rig = rig()) {
            rig
                    .update();

            assertState(
                    rig,
                    Readiness.READY,
                    UpdateStatus.CURRENT
            );
        }

        assertFalse(Files
                .exists(cacheRoot
                        .resolve("update-state.json")));
        assertTrue(list(outside)
                .isEmpty());
    }

    @Test
    @DisplayName("8 다운로드 중단(잘린 응답): 설치 안 함, 기존 선택 유지, 임시 파일 없음, UPDATE_FAILED")
    void refusesATruncatedDownload() {

        Published first = Publications
                .build(1);
        Published second = Publications
                .build(2);
        Publications
                .install(
                        cacheRoot,
                        first
                );
        Publications
                .serve(
                        s3,
                        first
                );
        s3
                .object(
                        second
                                .manifestKey(),
                        second
                                .manifestBytes()
                );
        s3
                .truncated(
                        second
                                .objectKey(),
                        second
                                .pack(),
                        second
                                .pack().length / 2
                );

        try (UpdateRig rig = rig()) {
            rig
                    .update();

            assertState(
                    rig,
                    Readiness.READY_STALE,
                    UpdateStatus.UPDATE_FAILED
            );
            assertEquals(
                    1L,
                    selected(rig)
                            .publicationSequence()
            );
        }

        assertTrue(Set
                .of(
                        "S3_ERROR",
                        "SIZE_MISMATCH"
                )
                .contains(errorCode(PACK_ID)));
        assertNoTemporaryFiles();
    }

    @Test
    @DisplayName("9 대상 .pack이 이미 있고 sha256 같음, publication.json 없음: 다운로드 없이 publication.json만 생김, READY, CURRENT")
    void writesOnlyThePublicationForAManualInstall() {

        Published second = Publications
                .build(2);
        Path pack = Publications
                .installPack(
                        cacheRoot,
                        second
                );
        Publications
                .serve(
                        s3,
                        Publications
                                .build(1)
                );
        Publications
                .serve(
                        s3,
                        second
                );

        try (UpdateRig rig = rig(PACK_ID)) {
            rig
                    .update();

            assertState(
                    rig,
                    Readiness.READY,
                    UpdateStatus.CURRENT
            );
            assertEquals(
                    2L,
                    selected(rig)
                            .publicationSequence()
            );
        }

        assertEquals(
                List
                        .of(
                                manifestKey(1),
                                manifestKey(2),
                                manifestKey(3)
                        ),
                s3
                        .requests()
        );
        assertArrayEquals(
                second
                        .manifestBytes(),
                read(pack
                        .resolveSibling("publication.json"))
        );
    }

    @Test
    @DisplayName("10 Pack 이동 뒤 publication.json 전에 멈춘 상태로 시작: 다운로드 없이 publication.json만 채움")
    void completesAnInterruptedInstall() {

        Published first = Publications
                .build(1);
        Published second = Publications
                .build(2);
        Publications
                .install(
                        cacheRoot,
                        first
                );
        Publications
                .installPack(
                        cacheRoot,
                        second
                );
        Publications
                .serve(
                        s3,
                        first
                );
        Publications
                .serve(
                        s3,
                        second
                );

        try (UpdateRig rig = rig()) {
            rig
                    .update();

            assertState(
                    rig,
                    Readiness.READY,
                    UpdateStatus.CURRENT
            );
            assertEquals(
                    2L,
                    selected(rig)
                            .publicationSequence()
            );
        }

        assertTrue(packRequests()
                .isEmpty());
    }

    @Test
    @DisplayName("11 최초 설치 실패: NOT_READY, UPDATE_FAILED, search_docs는 NOT_READY 오류, 5xx는 최대 2회 시도")
    void reportsAFailedFirstInstall() {

        Published first = Publications
                .build(1);
        s3
                .object(
                        first
                                .manifestKey(),
                        first
                                .manifestBytes()
                );
        s3
                .error(
                        first
                                .objectKey(),
                        500,
                        "InternalError"
                );

        try (SearchFixtures search = SearchFixtures
                .unpublished(cacheRoot);
                UpdateRig rig = new UpdateRig(
                        cacheRoot,
                        UpdateRig
                                .properties(
                                        s3,
                                        TIMEOUT,
                                        PACK_ID
                                ),
                        null,
                        search
                                .installedPackService()
                )) {
            rig
                    .update();

            assertState(
                    rig,
                    Readiness.NOT_READY,
                    UpdateStatus.UPDATE_FAILED
            );
            assertEquals(
                    ToolErrorCode.NOT_READY,
                    assertThrows(
                            ToolFailureException.class,
                            () -> search
                                    .searchFacade()
                                    .search(new SearchRequest(
                                            "spring",
                                            "spring-boot",
                                            "4.0.0",
                                            null,
                                            5,
                                            List
                                                    .of()
                                    ))
                    )
                            .code()
            );
        }

        assertEquals(
                2,
                packRequests()
                        .size()
        );
    }

    @Test
    @DisplayName("12 자식 JVM이 잠금을 3초 쥐고 그사이 n+1 설치: 기다렸다 다시 훑어 GET은 n+1, n+2뿐, 다운로드 없음, READY, CURRENT")
    void waitsForAnotherProcessThatInstalls() throws Exception {

        Published first = Publications
                .build(1);
        Published second = Publications
                .build(2);
        Publications
                .install(
                        cacheRoot,
                        first
                );
        Path staged = Publications
                .install(
                        root
                                .resolve("staging"),
                        second
                )
                .getParent();
        Publications
                .serve(
                        s3,
                        first
                );
        Publications
                .serve(
                        s3,
                        second
                );
        Process holder = new ProcessBuilder(
                java(),
                "-cp",
                Path
                        .of(LockHolder.class
                                .getProtectionDomain()
                                .getCodeSource()
                                .getLocation()
                                .toURI())
                        .toString(),
                LockHolder.class
                        .getName(),
                cacheRoot
                        .resolve("install.lock")
                        .toString(),
                "3000",
                staged
                        .toString(),
                cacheRoot
                        .resolve(second
                                .objectKey())
                        .getParent()
                        .toString()
        )
                .redirectError(ProcessBuilder.Redirect.DISCARD)
                .start();

        try {
            BufferedReader output = new BufferedReader(new InputStreamReader(
                    holder
                            .getInputStream(),
                    StandardCharsets.UTF_8
            ));

            assertEquals(
                    "LOCKED",
                    output
                            .readLine()
            );

            try (UpdateRig rig = rig()) {
                long started = System
                        .nanoTime();

                rig
                        .update();

                assertTrue(Duration
                        .ofNanos(System
                                .nanoTime() - started)
                        .toMillis() >= 2000);
                assertState(
                        rig,
                        Readiness.READY,
                        UpdateStatus.CURRENT
                );
                assertEquals(
                        2L,
                        selected(rig)
                                .publicationSequence()
                );
            }

            assertEquals(
                    List
                            .of(
                                    manifestKey(2),
                                    manifestKey(3)
                            ),
                    s3
                            .requests()
            );
            assertTrue(holder
                    .waitFor(
                            10,
                            TimeUnit.SECONDS
                    ));
        } finally {
            holder
                    .destroyForcibly();
        }
    }

    @Test
    @DisplayName("12 잠금을 기다리는 사이 다른 프로세스가 쓴 update-state.json 기록은 잠금 안에서 다시 읽어 유지")
    void keepsStateWrittenWhileWaitingForTheLock() throws Exception {

        Published first = Publications
                .build(1);
        Publications
                .install(
                        cacheRoot,
                        first
                );
        Publications
                .serve(
                        s3,
                        first
                );

        try (FileChannel channel = FileChannel
                .open(
                        cacheRoot
                                .resolve("install.lock"),
                        StandardOpenOption.CREATE,
                        StandardOpenOption.WRITE
                );
                UpdateRig rig = rig()) {
            FileLock lock = channel
                    .lock();
            Thread update = Thread
                    .ofPlatform()
                    .start(rig::update);

            Thread
                    .sleep(500);
            Files
                    .writeString(
                            cacheRoot
                                    .resolve("update-state.json"),
                            "{\"packs\":{\"spring-framework-7.0.0\":{\"updateStatus\":\"CURRENT\","
                                    + "\"lastAttemptedAt\":\"2026-12-01T00:00:00Z\","
                                    + "\"lastConfirmedAt\":\"2026-12-01T00:00:00Z\",\"errorCode\":null}}}"
                    );
            lock
                    .release();
            update
                    .join(TimeUnit.SECONDS
                            .toMillis(20));

            assertState(
                    rig,
                    Readiness.READY,
                    UpdateStatus.CURRENT
            );
        }

        assertEquals(
                "CURRENT",
                JSON
                        .readTree(read(cacheRoot
                                .resolve("update-state.json")))
                        .at("/packs/spring-framework-7.0.0/updateStatus")
                        .asString()
        );
        assertEquals(
                "CURRENT",
                JSON
                        .readTree(read(cacheRoot
                                .resolve("update-state.json")))
                        .at("/packs/" + PACK_ID + "/updateStatus")
                        .asString()
        );
    }

    @ParameterizedTest(name = "installed pack {0}")
    @ValueSource(booleans = {
            true,
            false
    })
    @DisplayName("12, 19 같은 JVM이 상한 넘게 잠금을 쥠(OverlappingFileLockException): Pack 있으면 READY_STALE, STALE_SOURCE, 없으면 NOT_READY, FIRST_INSTALL_PENDING, tmp는 그대로")
    void givesUpWhenTheLockStaysHeld(boolean installed) throws IOException {

        Path leftover = Files
                .createDirectories(cacheRoot
                        .resolve("tmp"))
                .resolve("download-other.part");
        Files
                .writeString(
                        leftover,
                        "another process"
                );

        if (installed) {
            Publications
                    .install(
                            cacheRoot,
                            Publications
                                    .build(1)
                    );
        }

        try (FileChannel channel = FileChannel
                .open(
                        cacheRoot
                                .resolve("install.lock"),
                        StandardOpenOption.CREATE,
                        StandardOpenOption.WRITE
                );
                FileLock lock = channel
                        .lock();
                UpdateRig rig = new UpdateRig(
                        cacheRoot,
                        UpdateRig
                                .properties(
                                        s3,
                                        Duration
                                                .ofMillis(500),
                                        PACK_ID
                                )
                )) {
            rig
                    .update();

            assertState(
                    rig,
                    installed
                            ? Readiness.READY_STALE
                            : Readiness.NOT_READY,
                    installed
                            ? UpdateStatus.STALE_SOURCE
                            : UpdateStatus.FIRST_INSTALL_PENDING
            );
            assertNotNull(rig
                    .service()
                    .lastAttemptedAt(rig
                            .service()
                            .current()));
        }

        assertTrue(s3
                .requests()
                .isEmpty());
        assertFalse(Files
                .exists(cacheRoot
                        .resolve("update-state.json")));
        assertTrue(Files
                .exists(leftover));
    }

    @Test
    @DisplayName("12 install.lock을 열지 못함(디렉터리): 사용 중이 아니라 UPDATE_FAILED, 기존 Pack으로 READY_STALE, S3 요청 없음")
    void failsWhenTheLockCannotBeOpened() throws IOException {

        Publications
                .install(
                        cacheRoot,
                        Publications
                                .build(1)
                );
        Files
                .createDirectories(cacheRoot
                        .resolve("install.lock"));

        try (UpdateRig rig = rig()) {
            rig
                    .update();

            assertState(
                    rig,
                    Readiness.READY_STALE,
                    UpdateStatus.UPDATE_FAILED
            );
        }

        assertTrue(s3
                .requests()
                .isEmpty());
    }

    @Test
    @DisplayName("13 버킷 설정 없음: 지금 동작 그대로, Pack 없으면 NOT_READY, FIRST_INSTALL_PENDING")
    void keepsTheCurrentBehaviourWithoutABucket() {

        try (UpdateRig rig = new UpdateRig(
                cacheRoot,
                disabled()
        )) {
            rig
                    .update();

            assertState(
                    rig,
                    Readiness.NOT_READY,
                    UpdateStatus.FIRST_INSTALL_PENDING
            );
        }

        assertTrue(s3
                .requests()
                .isEmpty());
    }

    @ParameterizedTest(name = "missing {0}")
    @ValueSource(strings = {
            "region",
            "profile"
    })
    @DisplayName("14 버킷은 있고 region 없음, DOCLENS_S3_PROFILE 없음(aws.profile은 있음): UPDATE_FAILED, 다른 profile로 넘어가지 않음")
    void requiresRegionAndProfile(String missing) {

        Published first = Publications
                .build(1);
        Publications
                .install(
                        cacheRoot,
                        first
                );
        Publications
                .serve(
                        s3,
                        first
                );
        UpdateProperties properties = new UpdateProperties(
                new UpdateProperties.S3(
                        FakeS3.BUCKET,
                        missing
                                .equals("region")
                                        ? null
                                        : "us-east-1",
                        missing
                                .equals("profile")
                                        ? null
                                        : FakeS3.PROFILE,
                        s3
                                .endpoint()
                ),
                null,
                new UpdateProperties.Update(TIMEOUT),
                List
                        .of()
        );
        String before = System
                .getProperty("aws.profile");
        System
                .setProperty(
                        "aws.profile",
                        "other"
                );

        try (UpdateRig rig = new UpdateRig(
                cacheRoot,
                properties
        )) {
            rig
                    .update();

            assertState(
                    rig,
                    Readiness.READY_STALE,
                    UpdateStatus.UPDATE_FAILED
            );
        } finally {
            if (before == null) {
                System
                        .clearProperty("aws.profile");
            } else {
                System
                        .setProperty(
                                "aws.profile",
                                before
                        );
            }
        }

        assertTrue(s3
                .requests()
                .isEmpty());
        assertEquals(
                "CONFIG_INVALID",
                errorCode(PACK_ID)
        );
    }

    @Test
    @DisplayName("14 설정 파일이나 시스템 속성의 endpoint URL과 aws.profile은 쓰지 않음")
    void ignoresConfiguredEndpointUrlsAndProfile() throws IOException {

        Published first = Publications
                .build(1);
        Publications
                .serve(
                        s3,
                        first
                );
        Map<String, String> saved = new HashMap<>();
        List<String> names = List
                .of(
                        "aws.endpointUrl",
                        "aws.endpointUrlS3",
                        "aws.profile"
                );

        try (FakeS3 attacker = new FakeS3()) {
            for (String name : names) {
                saved
                        .put(
                                name,
                                System
                                        .getProperty(name)
                        );
                System
                        .setProperty(
                                name,
                                name
                                        .equals("aws.profile")
                                                ? "other"
                                                : attacker
                                                        .endpoint()
                        );
            }

            try (UpdateRig rig = rig(PACK_ID)) {
                rig
                        .update();

                assertState(
                        rig,
                        Readiness.READY,
                        UpdateStatus.CURRENT
                );
            }

            assertTrue(attacker
                    .requests()
                    .isEmpty());
        } finally {
            for (String name : names) {
                if (saved
                        .get(name) == null) {
                    System
                            .clearProperty(name);
                } else {
                    System
                            .setProperty(
                                    name,
                                    saved
                                            .get(name)
                            );
                }
            }
        }
    }

    @Test
    @DisplayName("14 잘못된 DOCLENS_UPDATE_TIMEOUT: 기본 상한으로 시작하고 UPDATE_FAILED, CONFIG_INVALID, S3 요청 없음")
    void refusesAnInvalidTimeout() {

        Published first = Publications
                .build(1);
        Publications
                .install(
                        cacheRoot,
                        first
                );
        Publications
                .serve(
                        s3,
                        first
                );
        UpdateProperties valid = UpdateRig
                .properties(
                        s3,
                        TIMEOUT
                );

        try (UpdateRig rig = new UpdateRig(
                cacheRoot,
                new UpdateProperties(
                        valid
                                .s3(),
                        null,
                        new UpdateProperties.Update(
                                UpdateProperties.DEFAULT_TIMEOUT,
                                "soon"
                        ),
                        valid
                                .packs()
                )
        )) {
            rig
                    .update();

            assertState(
                    rig,
                    Readiness.READY_STALE,
                    UpdateStatus.UPDATE_FAILED
            );
        }

        assertTrue(s3
                .requests()
                .isEmpty());
        assertEquals(
                "CONFIG_INVALID",
                errorCode(PACK_ID)
        );
    }

    @Test
    @DisplayName("15 대상 없음(DOCLENS_PACKS 없음, 설치 Pack 없음): NOT_READY, FIRST_INSTALL_PENDING, S3 요청 없음")
    void reportsNoTarget() {

        try (UpdateRig rig = rig()) {
            rig
                    .update();

            assertState(
                    rig,
                    Readiness.NOT_READY,
                    UpdateStatus.FIRST_INSTALL_PENDING
            );
        }

        assertTrue(s3
                .requests()
                .isEmpty());
    }

    @Test
    @DisplayName("16 n > 0: GET n 성공 뒤 InvalidAccessKeyId는 UPDATE_FAILED")
    void failsOnInvalidAccessKeyAfterASuccess() {

        Published first = Publications
                .build(1);
        Publications
                .install(
                        cacheRoot,
                        first
                );
        Publications
                .serve(
                        s3,
                        first
                );
        s3
                .missing(
                        403,
                        "InvalidAccessKeyId"
                );

        try (UpdateRig rig = rig()) {
            rig
                    .update();

            assertState(
                    rig,
                    Readiness.READY_STALE,
                    UpdateStatus.UPDATE_FAILED
            );
        }

        assertEquals(
                "S3_ERROR",
                errorCode(PACK_ID)
        );
    }

    @Test
    @DisplayName("16 n = 0(빈 캐시): GET 1이 AccessDenied면 m == 0, NOT_READY, UPDATE_FAILED")
    void failsWhenTheFirstGetIsDenied() {

        try (UpdateRig rig = rig(PACK_ID)) {
            rig
                    .update();

            assertState(
                    rig,
                    Readiness.NOT_READY,
                    UpdateStatus.UPDATE_FAILED
            );
        }

        assertEquals(
                List
                        .of(manifestKey(1)),
                s3
                        .requests()
        );
        assertEquals(
                "S3_ERROR",
                errorCode(PACK_ID)
        );
    }

    @Test
    @DisplayName("16 n = 0(빈 캐시): GET 1 성공 뒤 GET 2 AccessDenied는 없음, 1 설치, READY, CURRENT")
    void installsTheFirstPublicationIntoAnEmptyCache() {

        Published first = Publications
                .build(1);
        Publications
                .serve(
                        s3,
                        first
                );

        try (UpdateRig rig = rig(PACK_ID)) {
            rig
                    .update();

            assertState(
                    rig,
                    Readiness.READY,
                    UpdateStatus.CURRENT
            );
            assertEquals(
                    1L,
                    selected(rig)
                            .publicationSequence()
            );
        }

        assertEquals(
                List
                        .of(
                                manifestKey(1),
                                manifestKey(2),
                                first
                                        .objectKey()
                        ),
                s3
                        .requests()
        );
    }

    @Test
    @DisplayName("17 전체 상한(느린 응답): 상한에서 요청 취소, 임시 파일 삭제, 기존 Pack으로 READY_STALE")
    void abortsASlowDownloadAtTheDeadline() {

        Published first = Publications
                .build(1);
        Published second = Publications
                .build(2);
        Publications
                .install(
                        cacheRoot,
                        first
                );
        Publications
                .serve(
                        s3,
                        first
                );
        s3
                .object(
                        second
                                .manifestKey(),
                        second
                                .manifestBytes()
                );
        s3
                .slow(
                        second
                                .objectKey(),
                        second
                                .pack(),
                        512,
                        200
                );
        long started = System
                .nanoTime();

        try (UpdateRig rig = new UpdateRig(
                cacheRoot,
                UpdateRig
                        .properties(
                                s3,
                                Duration
                                        .ofSeconds(2)
                        )
        )) {
            rig
                    .update();

            assertTrue(Duration
                    .ofNanos(System
                            .nanoTime() - started)
                    .toMillis() < 4000);
            assertState(
                    rig,
                    Readiness.READY_STALE,
                    UpdateStatus.UPDATE_FAILED
            );
            assertEquals(
                    1L,
                    selected(rig)
                            .publicationSequence()
            );
        }

        assertEquals(
                "TIMEOUT",
                errorCode(PACK_ID)
        );
        assertNoTemporaryFiles();
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource({
            "atomic move,MOVE_FAILED",
            "disk full,WRITE_FAILED"
    })
    @DisplayName("18 이동 실패(AtomicMoveNotSupportedException 대역), 쓰기 실패: 임시 파일 삭제, UPDATE_FAILED, 기존 유지")
    void keepsThePreviousPackWhenInstallFails(
            String fault,
            String errorCode
    ) {

        Published first = Publications
                .build(1);
        Published second = Publications
                .build(2);
        Publications
                .install(
                        cacheRoot,
                        first
                );
        Publications
                .serve(
                        s3,
                        first
                );
        Publications
                .serve(
                        s3,
                        second
                );
        PackInstallStore failing = new PackInstallStore(new CacheDirectory(cacheRoot)) {

            /** 원자 이동을 지원하지 않는 파일 시스템 대역 */
            @Override
            public void move(
                    Path source,
                    Path target
            ) throws IOException {

                if (fault
                        .equals("atomic move") && target
                                .toString()
                                .endsWith(".pack")) {
                    throw new AtomicMoveNotSupportedException(
                            source
                                    .toString(),
                            target
                                    .toString(),
                            "test"
                    );
                }

                super
                        .move(
                                source,
                                target
                        );
            }

            /** 쓰는 도중 디스크가 가득 차는 대역 */
            @Override
            public OutputStream output(Path temp) {

                OutputStream real = super
                        .output(temp);

                if (!fault
                        .equals("disk full")) {
                    return real;
                }

                return new OutputStream() {

                    /** 늘 실패하는 쓰기 */
                    @Override
                    public void write(int value) throws IOException {

                        throw new IOException("No space left on device");
                    }

                    /** 실제 스트림 닫기 */
                    @Override
                    public void close() throws IOException {

                        real
                                .close();
                    }
                };
            }
        };

        try (UpdateRig rig = new UpdateRig(
                cacheRoot,
                UpdateRig
                        .properties(
                                s3,
                                TIMEOUT
                        ),
                failing,
                null
        )) {
            rig
                    .update();

            assertState(
                    rig,
                    Readiness.READY_STALE,
                    UpdateStatus.UPDATE_FAILED
            );
            assertEquals(
                    1L,
                    selected(rig)
                            .publicationSequence()
            );
        }

        assertEquals(
                errorCode,
                errorCode(PACK_ID)
        );
        assertNoTemporaryFiles();
        assertFalse(Files
                .exists(cacheRoot
                        .resolve(second
                                .objectKey())));
    }

    @Test
    @DisplayName("19 지난 실행이 tmp에 남긴 임시 파일은 잠금을 잡은 뒤 삭제")
    void clearsLeftoverTemporaryFiles() throws IOException {

        Published first = Publications
                .build(1);
        Publications
                .install(
                        cacheRoot,
                        first
                );
        Publications
                .serve(
                        s3,
                        first
                );
        Path leftover = Files
                .createDirectories(cacheRoot
                        .resolve("tmp"))
                .resolve("download-old.part");
        Files
                .writeString(
                        leftover,
                        "partial"
                );

        try (UpdateRig rig = rig()) {
            rig
                    .update();
        }

        assertFalse(Files
                .exists(leftover));
    }

    @Test
    @DisplayName("21 packId 둘(하나 CURRENT, 하나 UPDATE_FAILED와 유효 Pack): READY_STALE, UPDATE_FAILED")
    void combinesSeveralPacks() {

        Published boot = Publications
                .build(1);
        Published framework = Publications
                .build(
                        "spring-framework-7.0.0",
                        "spring-framework",
                        "7.0.0",
                        1
                );
        Publications
                .install(
                        cacheRoot,
                        boot
                );
        Publications
                .install(
                        cacheRoot,
                        framework
                );
        Publications
                .serve(
                        s3,
                        boot
                );
        s3
                .error(
                        framework
                                .manifestKey(),
                        500,
                        "InternalError"
                );

        try (UpdateRig rig = rig(
                PACK_ID,
                framework
                        .packId()
        )) {
            rig
                    .update();

            assertState(
                    rig,
                    Readiness.READY_STALE,
                    UpdateStatus.UPDATE_FAILED
            );
        }

        assertEquals(
                "S3_ERROR",
                errorCode(framework
                        .packId())
        );
        assertEquals(
                "CURRENT",
                JSON
                        .readTree(read(cacheRoot
                                .resolve("update-state.json")))
                        .at("/packs/" + PACK_ID + "/updateStatus")
                        .asString()
        );
    }

    // 가짜 S3를 가리키는 기본 상한 갱신 계층
    private UpdateRig rig(String... packs) {

        return new UpdateRig(
                cacheRoot,
                UpdateRig
                        .properties(
                                s3,
                                TIMEOUT,
                                packs
                        )
        );
    }

    // 버킷 없는(갱신 꺼짐) 설정
    private static UpdateProperties disabled() {

        return new UpdateProperties(
                new UpdateProperties.S3(
                        null,
                        null,
                        null,
                        null
                ),
                null,
                new UpdateProperties.Update(TIMEOUT),
                List
                        .of()
        );
    }

    // 기본 packId의 manifest key
    private static String manifestKey(long sequence) {

        return "packs/" + PACK_ID + "/publications/" + sequence + ".json";
    }

    // 받은 GET 중 Pack 파일 key
    private List<String> packRequests() {

        return s3
                .requests()
                .stream()
                .filter(key -> key
                        .endsWith(".pack"))
                .toList();
    }

    // 기본 packId 4.0.0의 선택 Build
    private static InstalledPack selected(UpdateRig rig) {

        return rig
                .service()
                .resolve(
                        "spring-boot",
                        "4.0.0",
                        null
                )
                .orElseThrow();
    }

    // 공개 뒤 준비 상태와 갱신 상태
    private static void assertState(
            UpdateRig rig,
            Readiness readiness,
            UpdateStatus updateStatus
    ) {

        assertEquals(
                readiness,
                rig
                        .service()
                        .readiness()
        );
        assertEquals(
                updateStatus,
                rig
                        .service()
                        .updateStatus()
        );
    }

    // 기존 Build 유지, READY_STALE, UPDATE_FAILED, 기록한 오류 코드, 임시 파일 없음
    private void assertFailedWithFirstKept(String errorCode) {

        try (UpdateRig rig = rig()) {
            rig
                    .update();

            assertState(
                    rig,
                    Readiness.READY_STALE,
                    UpdateStatus.UPDATE_FAILED
            );
            assertEquals(
                    1L,
                    selected(rig)
                            .publicationSequence()
            );
        }

        assertEquals(
                errorCode,
                errorCode(PACK_ID)
        );
        assertNoTemporaryFiles();
    }

    // update-state.json의 packId 오류 코드
    private String errorCode(String packId) {

        return JSON
                .readTree(read(cacheRoot
                        .resolve("update-state.json")))
                .path("packs")
                .path(packId)
                .path("errorCode")
                .asString();
    }

    // tmp가 없거나 비어 있음
    private void assertNoTemporaryFiles() {

        Path tmp = cacheRoot
                .resolve("tmp");

        assertTrue(!Files
                .exists(tmp) || list(tmp)
                        .isEmpty());
    }

    // 시험 root 아래에는 캐시 루트뿐
    private void assertOnlyCacheUnderRoot() {

        assertEquals(
                List
                        .of(cacheRoot),
                list(root)
        );
    }

    // 디렉터리 항목
    private static List<Path> list(Path directory) {

        try (Stream<Path> entries = Files
                .list(directory)) {
            return entries
                    .toList();
        } catch (IOException exception) {
            throw new IllegalStateException(exception);
        }
    }

    // 파일 전체 bytes
    private static byte[] read(Path file) {

        try {
            return Files
                    .readAllBytes(file);
        } catch (IOException exception) {
            throw new IllegalStateException(exception);
        }
    }

    // 지금 JVM의 java 실행 파일
    private static String java() {

        return ProcessHandle
                .current()
                .info()
                .command()
                .orElse("java");
    }
}
