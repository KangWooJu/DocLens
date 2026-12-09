package io.github.kangwooju.doclens.mcp.update.facade;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import io.github.kangwooju.doclens.mcp.global.cache.CacheDirectory;
import io.github.kangwooju.doclens.mcp.global.response.type.Readiness;
import io.github.kangwooju.doclens.mcp.global.response.type.UpdateStatus;
import io.github.kangwooju.doclens.mcp.update.FakeS3;
import io.github.kangwooju.doclens.mcp.update.Publications;
import io.github.kangwooju.doclens.mcp.update.Publications.Published;
import io.github.kangwooju.doclens.mcp.update.UpdateRig;
import io.github.kangwooju.doclens.mcp.update.dto.UpdateProperties;
import io.github.kangwooju.doclens.mcp.update.handler.FakeChannel;
import tools.jackson.databind.json.JsonMapper;

/** 가짜 HTTPS Release 채널을 상대로 한 시작 시 Pack 갱신과 채널별 캐시 시험 */
@DisplayName("공개 채널 Pack 갱신")
class PackUpdateChannelTests {

    private static final JsonMapper JSON = JsonMapper
            .builder()
            .build();

    private static final String PACK_ID = Publications.PACK_ID;

    @TempDir
    Path root;

    private Path cacheRoot;

    private FakeChannel channel;

    // 시험마다 새 가짜 채널과 root/cache 캐시 루트
    @BeforeEach
    void start() throws IOException {

        cacheRoot = root
                .resolve("cache");
        Files
                .createDirectories(cacheRoot);
        channel = new FakeChannel();
    }

    // 가짜 채널 종료
    @AfterEach
    void stop() {

        channel
                .close();
    }

    @Test
    @DisplayName("빈 캐시 첫 설치: channels/<URL 해시> 아래 설치와 갱신 기록, 캐시 루트에는 packs 없음, READY, CURRENT")
    void installsUnderTheChannelDirectory() {

        Published first = Publications
                .build(1);
        channel
                .publish(first);
        UpdateProperties properties = channel
                .properties(PACK_ID);

        try (UpdateRig rig = rig(properties)) {
            rig
                    .update();

            assertEquals(
                    Readiness.READY,
                    rig
                            .service()
                            .readiness()
            );
            assertEquals(
                    UpdateStatus.CURRENT,
                    rig
                            .service()
                            .updateStatus()
            );
        }

        Path channelRoot = channelRoot(properties);

        assertArrayEquals(
                first
                        .manifestBytes(),
                read(channelRoot
                        .resolve(first
                                .objectKey())
                        .resolveSibling("publication.json"))
        );
        assertEquals(
                "CURRENT",
                JSON
                        .readTree(read(channelRoot
                                .resolve("update-state.json")))
                        .at("/packs/" + PACK_ID + "/updateStatus")
                        .asString()
        );
        assertTrue(Files
                .exists(channelRoot
                        .resolve("install.lock")));
        assertFalse(Files
                .exists(cacheRoot
                        .resolve("packs")));
        assertFalse(Files
                .exists(cacheRoot
                        .resolve("update-state.json")));
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource({
            "checksum,CHECKSUM_MISMATCH",
            "short body,SIZE_MISMATCH"
    })
    @DisplayName("채널 Pack의 checksum, 크기 불일치: 설치 안 함, 임시 파일 없음, NOT_READY, UPDATE_FAILED")
    void refusesAMismatchedPack(
            String mismatch,
            String errorCode
    ) {

        Published first = Publications
                .build(1);
        Published served = mismatch
                .equals("checksum")
                        ? first
                                .with(
                                        "checksum",
                                        "sha256:" + "0"
                                                .repeat(64)
                                )
                                .with(
                                        "objectKey",
                                        "packs/" + PACK_ID + "/" + first
                                                .buildId() + "/" + "0"
                                                        .repeat(64) + ".pack"
                                )
                        : first
                                .with(
                                        "sizeBytes",
                                        first
                                                .pack().length + 10
                                );
        channel
                .publish(
                        served,
                        first
                                .pack()
                );
        UpdateProperties properties = channel
                .properties(PACK_ID);

        try (UpdateRig rig = rig(properties)) {
            rig
                    .update();

            assertEquals(
                    Readiness.NOT_READY,
                    rig
                            .service()
                            .readiness()
            );
            assertEquals(
                    UpdateStatus.UPDATE_FAILED,
                    rig
                            .service()
                            .updateStatus()
            );
        }

        Path channelRoot = channelRoot(properties);

        assertEquals(
                errorCode,
                JSON
                        .readTree(read(channelRoot
                                .resolve("update-state.json")))
                        .at("/packs/" + PACK_ID + "/errorCode")
                        .asString()
        );
        assertFalse(Files
                .exists(channelRoot
                        .resolve("packs")));
        assertEquals(
                List
                        .of(),
                list(channelRoot
                        .resolve("tmp"))
        );
    }

    @Test
    @DisplayName("같은 캐시에서 S3와 채널을 번갈아 써도 서로 다른 publication 1로 MANIFEST_CHANGED 없이 각자 CURRENT, 모델 경로는 공유")
    void keepsChannelsApart() throws IOException {

        Published fromS3 = Publications
                .build(1);
        Published fromChannel = fromS3
                .with(
                        "channelKey",
                        "release:document:spring-boot:4.0.0"
                );
        Publications
                .install(
                        cacheRoot,
                        fromS3
                );
        channel
                .publish(fromChannel);
        UpdateProperties channelProperties = channel
                .properties(PACK_ID);

        try (UpdateRig rig = rig(channelProperties)) {
            rig
                    .update();

            assertEquals(
                    UpdateStatus.CURRENT,
                    rig
                            .service()
                            .updateStatus()
            );
        }

        try (FakeS3 s3 = new FakeS3()) {
            Publications
                    .serve(
                            s3,
                            fromS3
                    );

            try (UpdateRig rig = new UpdateRig(
                    cacheRoot,
                    UpdateRig
                            .properties(
                                    s3,
                                    Duration
                                            .ofSeconds(10),
                                    PACK_ID
                            )
            )) {
                rig
                        .update();

                assertEquals(
                        UpdateStatus.CURRENT,
                        rig
                                .service()
                                .updateStatus()
                );
            }

            assertEquals(
                    List
                            .of(
                                    fromS3
                                            .manifestKey(),
                                    "packs/" + PACK_ID + "/publications/2.json"
                            ),
                    s3
                            .requests()
            );
        }

        assertArrayEquals(
                fromChannel
                        .manifestBytes(),
                read(channelRoot(channelProperties)
                        .resolve(fromChannel
                                .objectKey())
                        .resolveSibling("publication.json"))
        );
        assertArrayEquals(
                fromS3
                        .manifestBytes(),
                read(cacheRoot
                        .resolve(fromS3
                                .objectKey())
                        .resolveSibling("publication.json"))
        );

        CacheDirectory cache = new CacheDirectory(cacheRoot);

        assertEquals(
                cache
                        .root(),
                cache
                        .forChannel(channelProperties
                                .channelUrl())
                        .root()
        );
    }

    // 가짜 채널을 Pack 원본으로 쓰는 갱신 계층
    private UpdateRig rig(UpdateProperties properties) {

        return new UpdateRig(
                cacheRoot,
                properties,
                channel
                        .handler(properties)
        );
    }

    // 설정 채널 URL의 캐시 하위 디렉터리
    private Path channelRoot(UpdateProperties properties) {

        return new CacheDirectory(cacheRoot)
                .forChannel(properties
                        .channelUrl())
                .installLock()
                .getParent();
    }

    // 디렉터리 항목, 없으면 빈 목록
    private static List<Path> list(Path directory) {

        if (!Files
                .isDirectory(directory)) {
            return List
                    .of();
        }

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
}
