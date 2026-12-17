package io.github.kangwooju.doclens.mcp.pack.store;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileTime;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.slf4j.LoggerFactory;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.github.kangwooju.doclens.core.pack.fixture.TestPacks;
import io.github.kangwooju.doclens.core.pack.support.PackFiles;
import io.github.kangwooju.doclens.mcp.global.cache.CacheDirectory;
import io.github.kangwooju.doclens.mcp.global.mcp.dto.ServerIdentity;
import io.github.kangwooju.doclens.mcp.pack.PackInstalls;
import io.github.kangwooju.doclens.mcp.pack.dto.InstalledPack;
import io.github.kangwooju.doclens.mcp.pack.store.InstalledPackStore.PackSnapshot;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@DisplayName("설치 Pack 탐색")
class InstalledPackStoreTests {

    private static final String BUILD_1 = "11111111-1111-4111-8111-111111111111";

    private static final String BUILD_2 = "22222222-2222-4222-8222-222222222222";

    private static final String BUILD_3 = "33333333-3333-4333-8333-333333333333";

    private static final String BUILD_4 = "44444444-4444-4444-8444-444444444444";

    private static final String BUILD_5 = "55555555-5555-4555-8555-555555555555";

    private static final String RECORD_FILE = "validated.json";

    private static final String CHECKSUM_PLACEHOLDER = "<checksum>";

    private static final JsonMapper JSON = JsonMapper
            .builder()
            .build();

    @TempDir
    Path cacheRoot;

    @TempDir
    Path elsewhere;

    @Test
    @DisplayName("설치 경로 규칙을 지킨 Pack 발견과 메타데이터")
    void findsInstalledPacks() {

        Path file = PackInstalls
                .install(
                        cacheRoot,
                        pack()
                );
        PackInstalls
                .install(
                        cacheRoot,
                        pack()
                                .version("3.5.0")
                                .buildId(BUILD_2)
                );

        try (PackSnapshot snapshot = scan()) {
            List<InstalledPack> installed = snapshot
                    .installed();

            assertEquals(
                    2,
                    installed
                            .size()
            );

            InstalledPack first = installed
                    .stream()
                    .filter(pack -> pack
                            .exactVersion()
                            .equals(TestPacks.VERSION))
                    .findFirst()
                    .orElseThrow();

            assertEquals(
                    "spring-boot-4.0.0-test",
                    first
                            .packId()
            );
            assertEquals(
                    TestPacks.PROJECT,
                    first
                            .project()
            );
            assertEquals(
                    PackFiles
                            .sha256(file),
                    first
                            .checksum()
            );
            assertNull(first
                    .publicationSequence());
            assertEquals(
                    List
                            .of(
                                    "BM25",
                                    "SECTIONS",
                                    "VARIANTS"
                            ),
                    first
                            .capabilities()
            );
        }
    }

    @Test
    @DisplayName("packs 디렉터리 없음의 빈 목록")
    void emptyWithoutPacksDirectory() {

        try (PackSnapshot snapshot = scan()) {
            assertTrue(snapshot
                    .installed()
                    .isEmpty());
        }
    }

    @Test
    @DisplayName("이름과 다른 SHA-256 파일 거절")
    void skipsChecksumMismatch() throws IOException {

        Path file = PackInstalls
                .install(
                        cacheRoot,
                        pack()
                );
        Files
                .move(
                        file,
                        file
                                .resolveSibling("0"
                                        .repeat(64) + ".pack")
                );

        assertNothingInstalled();
    }

    @Test
    @DisplayName("심볼릭 링크 파일과 디렉터리 거절")
    void skipsSymbolicLinks() throws IOException {

        Path file = PackInstalls
                .install(
                        elsewhere,
                        pack()
                );
        Path relative = elsewhere
                .relativize(file);
        Path linkedFile = cacheRoot
                .resolve(relative);
        Files
                .createDirectories(linkedFile
                        .getParent());
        Files
                .createSymbolicLink(
                        linkedFile,
                        file
                );

        assertNothingInstalled();

        Files
                .delete(linkedFile);
        Files
                .delete(linkedFile
                        .getParent());
        Files
                .createSymbolicLink(
                        linkedFile
                                .getParent(),
                        file
                                .getParent()
                );

        assertNothingInstalled();
    }

    @Test
    @DisplayName("디렉터리와 다른 packId 거절")
    void skipsLocationMismatch() throws IOException {

        Path file = PackInstalls
                .install(
                        cacheRoot,
                        pack()
                );
        Path moved = cacheRoot
                .resolve("packs/other-pack")
                .resolve(file
                        .getParent()
                        .getFileName())
                .resolve(file
                        .getFileName());
        Files
                .createDirectories(moved
                        .getParent());
        Files
                .move(
                        file,
                        moved
                );

        assertNothingInstalled();
    }

    @Test
    @DisplayName("Pack 검증 실패 파일 거절")
    void skipsInvalidPack() throws IOException {

        Path junk = elsewhere
                .resolve("junk");
        Files
                .writeString(
                        junk,
                        "not a pack",
                        StandardCharsets.UTF_8
                );
        Path target = cacheRoot
                .resolve("packs/spring-boot-4.0.0-test")
                .resolve(BUILD_1)
                .resolve(PackFiles
                        .sha256(junk)
                        .substring("sha256:"
                                .length()) + ".pack");
        Files
                .createDirectories(target
                        .getParent());
        Files
                .move(
                        junk,
                        target
                );

        assertNothingInstalled();
    }

    @Test
    @DisplayName("같은 buildId 두 번째 파일 거절")
    void skipsDuplicateBuild() {

        PackInstalls
                .install(
                        cacheRoot,
                        pack()
                );
        PackInstalls
                .install(
                        cacheRoot,
                        pack()
                                .chunk("Another body")
                );

        try (PackSnapshot snapshot = scan()) {
            assertEquals(
                    1,
                    snapshot
                            .installed()
                            .size()
            );
        }
    }

    @Test
    @DisplayName("같은 packId 여러 Build에서 발행 번호가 큰 두 Build 선택과 번호")
    void picksHighestPublications() {

        PackInstalls
                .publish(
                        build(BUILD_1),
                        1
                );
        PackInstalls
                .publish(
                        build(BUILD_2),
                        3
                );
        PackInstalls
                .publish(
                        build(BUILD_3),
                        2
                );

        try (PackSnapshot snapshot = scan()) {
            assertEquals(
                    Set
                            .of(
                                    BUILD_2,
                                    BUILD_3
                            ),
                    buildIds(snapshot)
            );
            assertEquals(
                    3L,
                    snapshot
                            .installed()
                            .stream()
                            .filter(pack -> pack
                                    .buildId()
                                    .equals(BUILD_2))
                            .findFirst()
                            .orElseThrow()
                            .publicationSequence()
            );
        }
    }

    @Test
    @DisplayName("최신 Build 파일 손상 시 그다음 번호 Build 선택")
    void skipsDamagedLatestBuild() throws IOException {

        PackInstalls
                .publish(
                        build(BUILD_1),
                        1
                );
        PackInstalls
                .publish(
                        build(BUILD_2),
                        2
                );
        Path latest = build(BUILD_3);
        PackInstalls
                .publish(
                        latest,
                        3
                );
        Files
                .writeString(
                        latest,
                        "broken",
                        StandardCharsets.UTF_8
                );

        try (PackSnapshot snapshot = scan()) {
            assertEquals(
                    Set
                            .of(
                                    BUILD_1,
                                    BUILD_2
                            ),
                    buildIds(snapshot)
            );
        }
    }

    @Test
    @DisplayName("최신 Build 파일을 읽을 수 없으면 건너뛰고 그다음 번호 Build 선택")
    void skipsUnreadableLatestBuild() throws IOException {

        PackInstalls
                .publish(
                        build(BUILD_1),
                        1
                );
        PackInstalls
                .publish(
                        build(BUILD_2),
                        2
                );
        Path latest = build(BUILD_3);
        PackInstalls
                .publish(
                        latest,
                        3
                );
        makeUnreadable(latest);

        try (PackSnapshot snapshot = scan()) {
            assertEquals(
                    Set
                            .of(
                                    BUILD_1,
                                    BUILD_2
                            ),
                    buildIds(snapshot)
            );
        }
    }

    @Test
    @DisplayName("publication.json Build 넷과 없는 Build 하나 중 번호가 큰 둘만 열고 나머지는 읽지 않기")
    void opensTwoBuildsPerPack() throws IOException {

        Path first = build(BUILD_1);
        Path second = build(BUILD_2);
        Path withoutPublication = build(BUILD_5);

        PackInstalls
                .publish(
                        first,
                        1
                );
        PackInstalls
                .publish(
                        second,
                        2
                );
        PackInstalls
                .publish(
                        build(BUILD_3),
                        3
                );
        PackInstalls
                .publish(
                        build(BUILD_4),
                        4
                );
        setModified(
                withoutPublication,
                "2030-01-01T00:00:00Z"
        );
        makeUnreadable(first);
        makeUnreadable(second);
        makeUnreadable(withoutPublication);

        Logger logger = (Logger) LoggerFactory
                .getLogger(InstalledPackStore.class);
        ListAppender<ILoggingEvent> skipped = new ListAppender<>();
        skipped
                .start();
        logger
                .addAppender(skipped);

        try (PackSnapshot snapshot = scan()) {
            assertEquals(
                    Set
                            .of(
                                    BUILD_3,
                                    BUILD_4
                            ),
                    buildIds(snapshot)
            );
        } finally {
            logger
                    .detachAppender(skipped);
        }

        assertTrue(skipped.list
                .stream()
                .map(ILoggingEvent::getFormattedMessage)
                .noneMatch(message -> message
                        .contains("pack skipped")));
    }

    @Test
    @DisplayName("publication.json Build가 없으면 수정 시각이 늦은 Build 둘만 열기")
    void opensTwoLatestUnknownBuilds() throws IOException {

        setModified(
                build(BUILD_1),
                "2026-11-01T00:00:00Z"
        );
        setModified(
                build(BUILD_2),
                "2026-11-03T00:00:00Z"
        );
        setModified(
                build(BUILD_3),
                "2026-11-02T00:00:00Z"
        );

        try (PackSnapshot snapshot = scan()) {
            assertEquals(
                    Set
                            .of(
                                    BUILD_2,
                                    BUILD_3
                            ),
                    buildIds(snapshot)
            );
            assertTrue(snapshot
                    .installed()
                    .stream()
                    .allMatch(pack -> pack
                            .publicationSequence() == null));
        }
    }

    @Test
    @DisplayName("packId, buildId, checksum이 이름과 다르거나 깨진 publication.json Build는 모름으로 처리")
    void treatsMismatchedPublicationAsUnknown() throws IOException {

        Path valid = build(BUILD_1);
        Path otherPack = build(BUILD_2);
        Path otherBuild = build(BUILD_3);
        Path otherChecksum = build(BUILD_4);
        Path malformed = build(BUILD_5);

        PackInstalls
                .publish(
                        valid,
                        1
                );
        PackInstalls
                .publish(
                        otherPack,
                        "{\"publicationSequence\":5,\"packId\":\"other-pack-1.0.0\",\"buildId\":\"" + BUILD_2
                                + "\",\"checksum\":\"" + PackFiles
                                        .sha256(otherPack) + "\"}"
                );
        PackInstalls
                .publish(
                        otherBuild,
                        "{\"publicationSequence\":6,\"packId\":\"spring-boot-4.0.0-test\",\"buildId\":\"" + BUILD_1
                                + "\",\"checksum\":\"" + PackFiles
                                        .sha256(otherBuild) + "\"}"
                );
        PackInstalls
                .publish(
                        otherChecksum,
                        "{\"publicationSequence\":7,\"packId\":\"spring-boot-4.0.0-test\",\"buildId\":\"" + BUILD_4
                                + "\",\"checksum\":\"sha256:" + "0"
                                        .repeat(64) + "\"}"
                );
        PackInstalls
                .publish(
                        malformed,
                        "{not json"
                );

        try (PackSnapshot snapshot = scan()) {
            assertEquals(
                    Set
                            .of(BUILD_1),
                    buildIds(snapshot)
            );
        }

        Files
                .delete(valid
                        .resolveSibling("publication.json"));
        setModified(
                valid,
                "2026-11-01T00:00:00Z"
        );
        setModified(
                otherPack,
                "2026-11-02T00:00:00Z"
        );
        setModified(
                otherBuild,
                "2026-11-05T00:00:00Z"
        );
        setModified(
                otherChecksum,
                "2026-11-04T00:00:00Z"
        );
        setModified(
                malformed,
                "2026-11-03T00:00:00Z"
        );

        try (PackSnapshot snapshot = scan()) {
            assertEquals(
                    Set
                            .of(
                                    BUILD_3,
                                    BUILD_4
                            ),
                    buildIds(snapshot)
            );
            assertTrue(snapshot
                    .installed()
                    .stream()
                    .allMatch(pack -> pack
                            .publicationSequence() == null));
        }
    }

    @Test
    @DisplayName("sha256과 버전이 맞는 검증 기록이 있으면 무거운 검사 생략")
    void skipsHeavyChecksWithMatchingRecord() throws IOException, SQLException {

        Path file = tampered();

        try (PackSnapshot snapshot = scan(PackInstalls.RELEASE)) {
            assertTrue(snapshot
                    .installed()
                    .isEmpty());
        }

        assertFalse(Files
                .exists(file
                        .resolveSibling(RECORD_FILE)));

        writeRecord(
                file,
                "{\"checksum\":\"" + PackFiles
                        .sha256(file) + "\",\"validatorVersion\":\"1.0.0\"}"
        );

        // 논리 hash를 바꾼 파일이 열리면 논리 hash 재계산을 건너뛴 것
        try (PackSnapshot snapshot = scan(PackInstalls.RELEASE)) {
            assertEquals(
                    1,
                    snapshot
                            .installed()
                            .size()
            );
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("fullValidationRecords")
    @DisplayName("검증 기록이 없거나 깨졌거나 sha256, 버전이 다르거나 개발 빌드면 전체 검증")
    void validatesFullyWithoutMatchingRecord(
            String label,
            String record,
            ServerIdentity identity
    ) throws IOException, SQLException {

        Path file = tampered();

        if (record != null) {
            writeRecord(
                    file,
                    record
                            .replace(
                                    CHECKSUM_PLACEHOLDER,
                                    PackFiles
                                            .sha256(file)
                            )
            );
        }

        // 논리 hash를 바꾼 파일이 거절되면 전체 검증을 한 것
        try (PackSnapshot snapshot = scan(identity)) {
            assertTrue(snapshot
                    .installed()
                    .isEmpty());
        }
    }

    @Test
    @DisplayName("전체 검증 통과 시 출시 버전은 sha256과 버전 기록 원자 쓰기, 개발 빌드는 쓰지 않음")
    void writesRecordAfterFullValidation() {

        Path file = build(BUILD_1);
        Path record = file
                .resolveSibling(RECORD_FILE);

        try (PackSnapshot snapshot = scan(PackInstalls.DEV)) {
            assertEquals(
                    1,
                    snapshot
                            .installed()
                            .size()
            );
        }

        assertFalse(Files
                .exists(record));

        try (PackSnapshot snapshot = scan(PackInstalls.RELEASE)) {
            assertEquals(
                    1,
                    snapshot
                            .installed()
                            .size()
            );
        }

        JsonNode json = JSON
                .readTree(record
                        .toFile());

        assertEquals(
                PackFiles
                        .sha256(file),
                json
                        .path("checksum")
                        .asString()
        );
        assertEquals(
                "1.0.0",
                json
                        .path("validatorVersion")
                        .asString()
        );
        assertEquals(
                Set
                        .of(
                                file
                                        .getFileName()
                                        .toString(),
                                RECORD_FILE
                        ),
                fileNames(file
                        .getParent())
        );
    }

    @Test
    @DisplayName("기록 뒤 내용이 바뀐 파일은 남은 기록과 무관하게 이름과 다른 sha256으로 거절")
    void rejectsChangedFileWithStaleRecord() throws IOException {

        Path file = build(BUILD_1);

        try (PackSnapshot snapshot = scan(PackInstalls.RELEASE)) {
            assertEquals(
                    1,
                    snapshot
                            .installed()
                            .size()
            );
        }

        assertTrue(Files
                .isRegularFile(file
                        .resolveSibling(RECORD_FILE)));

        Files
                .write(
                        file,
                        new byte[] {0},
                        StandardOpenOption.APPEND
                );

        try (PackSnapshot snapshot = scan(PackInstalls.RELEASE)) {
            assertTrue(snapshot
                    .installed()
                    .isEmpty());
        }
    }

    @Test
    @DisplayName("여러 packId 병렬 훑기 결과가 순차 훑기와 같은 packId 이름 순서, Build 선택, 겹친 buildId 처리")
    void parallelScanKeepsSequentialResult() {

        List<String> expected = new ArrayList<>();

        for (int pack = 1; pack <= 5; pack++) {
            String version = pack + ".0.0";

            publishBuild(
                    version,
                    buildId(
                            pack,
                            1
                    ),
                    1
            );
            publishBuild(
                    version,
                    buildId(
                            pack,
                            2
                    ),
                    3
            );
            publishBuild(
                    version,
                    buildId(
                            pack,
                            3
                    ),
                    2
            );
            expected
                    .add("spring-boot-" + version + "-test/" + buildId(
                            pack,
                            2
                    ));
            expected
                    .add("spring-boot-" + version + "-test/" + buildId(
                            pack,
                            3
                    ));
        }

        // 앞 packId에서 이미 연 buildId라 번호가 가장 커도 거절되고 다음 번호 Build 선택
        publishBuild(
                "2.0.0",
                buildId(
                        1,
                        2
                ),
                4
        );

        try (PackSnapshot snapshot = scan(PackInstalls.RELEASE)) {
            assertEquals(
                    expected,
                    snapshot
                            .installed()
                            .stream()
                            .map(pack -> pack
                                    .packId() + "/" + pack
                                            .buildId())
                            .toList()
            );
        }
    }

    // 전체 검증을 하게 되는 기록과 서버 정보
    private static Stream<Arguments> fullValidationRecords() {

        String matching = "{\"checksum\":\"" + CHECKSUM_PLACEHOLDER + "\",\"validatorVersion\":\"%s\"}";

        return Stream
                .of(
                        Arguments
                                .of(
                                        "기록 없음",
                                        null,
                                        PackInstalls.RELEASE
                                ),
                        Arguments
                                .of(
                                        "깨진 JSON",
                                        "{not json",
                                        PackInstalls.RELEASE
                                ),
                        Arguments
                                .of(
                                        "빈 파일",
                                        "",
                                        PackInstalls.RELEASE
                                ),
                        Arguments
                                .of(
                                        "다른 sha256",
                                        "{\"checksum\":\"sha256:" + "0"
                                                .repeat(64) + "\",\"validatorVersion\":\"1.0.0\"}",
                                        PackInstalls.RELEASE
                                ),
                        Arguments
                                .of(
                                        "다른 버전",
                                        matching
                                                .formatted("0.9.0"),
                                        PackInstalls.RELEASE
                                ),
                        Arguments
                                .of(
                                        "SNAPSHOT 버전",
                                        matching
                                                .formatted("1.1.0-SNAPSHOT"),
                                        new ServerIdentity(
                                                "doclens",
                                                "1.1.0-SNAPSHOT",
                                                "2025-06-18"
                                        )
                                ),
                        Arguments
                                .of(
                                        "개발 빌드",
                                        matching
                                                .formatted("dev"),
                                        PackInstalls.DEV
                                )
                );
    }

    // 논리 hash 기록만 바꾸고 새 sha256 이름으로 옮긴 파일, 전체 검증만 거절
    private Path tampered() throws IOException, SQLException {

        Path file = build(BUILD_1);

        try (Connection connection = DriverManager
                .getConnection("jdbc:sqlite:" + file);
             Statement statement = connection
                     .createStatement()) {
            statement
                    .executeUpdate("UPDATE pack_meta SET value = '\"sha256:" + "0"
                            .repeat(64) + "\"' WHERE key = 'logicalContentSha256'");
        }

        return Files
                .move(
                        file,
                        file
                                .resolveSibling(PackFiles
                                        .sha256(file)
                                        .substring("sha256:"
                                                .length()) + ".pack")
                );
    }

    // Pack 파일 옆에 검증 기록 쓰기
    private static void writeRecord(
            Path packFile,
            String json
    ) throws IOException {

        Files
                .writeString(
                        packFile
                                .resolveSibling(RECORD_FILE),
                        json,
                        StandardCharsets.UTF_8
                );
    }

    // 버전별 packId 아래 buildId 하나 설치와 발행 번호
    private void publishBuild(
            String version,
            String buildId,
            long publicationSequence
    ) {

        PackInstalls
                .publish(
                        PackInstalls
                                .install(
                                        cacheRoot,
                                        pack()
                                                .version(version)
                                                .buildId(buildId)
                                ),
                        publicationSequence
                );
    }

    // packId 번호와 Build 번호로 만든 UUID 모양 buildId
    private static String buildId(
            int pack,
            int build
    ) {

        return "%08d-0000-4000-8000-%012d"
                .formatted(
                        pack,
                        build
                );
    }

    // 디렉터리 항목 이름 집합
    private static Set<String> fileNames(Path directory) {

        try (Stream<Path> entries = Files
                .list(directory)) {
            return entries
                    .map(entry -> entry
                            .getFileName()
                            .toString())
                    .collect(Collectors
                            .toSet());
        } catch (IOException exception) {
            throw new IllegalStateException(exception);
        }
    }

    // 문서 하나, 청크 하나인 기본 Pack builder
    private static TestPacks.Builder pack() {

        return TestPacks
                .builder()
                .document("overview")
                .chunk("Spring Boot overview");
    }

    // 기본 packId 아래 buildId 하나 설치
    private Path build(String buildId) {

        return PackInstalls
                .install(
                        cacheRoot,
                        pack()
                                .buildId(buildId)
                );
    }

    // 시험 캐시 루트 기준 개발 빌드 Store 훑기
    private PackSnapshot scan() {

        return scan(PackInstalls.DEV);
    }

    // 시험 캐시 루트와 서버 정보 기준 Store 훑기
    private PackSnapshot scan(ServerIdentity identity) {

        return new InstalledPackStore(
                new CacheDirectory(cacheRoot),
                identity
        )
                .scan();
    }

    // 스냅숏의 buildId 집합
    private static Set<String> buildIds(PackSnapshot snapshot) {

        return snapshot
                .installed()
                .stream()
                .map(InstalledPack::buildId)
                .collect(Collectors
                        .toSet());
    }

    // 파일 수정 시각 지정
    private static void setModified(
            Path file,
            String instant
    ) throws IOException {

        Files
                .setLastModifiedTime(
                        file,
                        FileTime
                                .from(Instant
                                        .parse(instant))
                );
    }

    // 읽기 권한 제거, 그래도 읽히는 환경(root 등)이면 시험 건너뜀
    private static void makeUnreadable(Path file) throws IOException {

        Files
                .setPosixFilePermissions(
                        file,
                        Set
                                .of()
                );
        assumeFalse(
                Files
                        .isReadable(file),
                "this process can still read files without permission"
        );
    }

    // 설치 Pack 없음 확인
    private void assertNothingInstalled() {

        try (PackSnapshot snapshot = scan()) {
            assertTrue(snapshot
                    .installed()
                    .isEmpty());
        }
    }
}
