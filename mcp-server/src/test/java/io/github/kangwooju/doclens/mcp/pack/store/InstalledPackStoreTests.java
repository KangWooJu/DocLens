package io.github.kangwooju.doclens.mcp.pack.store;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.github.kangwooju.doclens.core.pack.fixture.TestPacks;
import io.github.kangwooju.doclens.core.pack.support.PackFiles;
import io.github.kangwooju.doclens.mcp.global.cache.CacheDirectory;
import io.github.kangwooju.doclens.mcp.pack.PackInstalls;
import io.github.kangwooju.doclens.mcp.pack.dto.InstalledPack;
import io.github.kangwooju.doclens.mcp.pack.store.InstalledPackStore.PackSnapshot;

@DisplayName("설치 Pack 탐색")
class InstalledPackStoreTests {

    private static final String BUILD_1 = "11111111-1111-4111-8111-111111111111";

    private static final String BUILD_2 = "22222222-2222-4222-8222-222222222222";

    private static final String BUILD_3 = "33333333-3333-4333-8333-333333333333";

    private static final String BUILD_4 = "44444444-4444-4444-8444-444444444444";

    private static final String BUILD_5 = "55555555-5555-4555-8555-555555555555";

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

    // 시험 캐시 루트 기준 Store 훑기
    private PackSnapshot scan() {

        return new InstalledPackStore(new CacheDirectory(cacheRoot))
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
