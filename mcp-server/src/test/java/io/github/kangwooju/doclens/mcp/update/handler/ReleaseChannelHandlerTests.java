package io.github.kangwooju.doclens.mcp.update.handler;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import io.github.kangwooju.doclens.mcp.update.Publications;
import io.github.kangwooju.doclens.mcp.update.Publications.Published;
import io.github.kangwooju.doclens.mcp.update.dto.S3Reply;
import io.github.kangwooju.doclens.mcp.update.dto.UpdateProperties;
import io.github.kangwooju.doclens.mcp.update.exception.PackUpdateException;
import io.github.kangwooju.doclens.mcp.update.type.UpdateFailure;

/** 가짜 HTTPS 채널을 상대로 한 공개 Release 채널 Handler 시험 */
@DisplayName("공개 Release 채널 Handler")
class ReleaseChannelHandlerTests {

    private static final Duration TIMEOUT = Duration
            .ofSeconds(10);

    private FakeChannel channel;

    // 시험마다 새 가짜 채널
    @BeforeEach
    void start() throws IOException {

        channel = new FakeChannel();
    }

    // 가짜 채널 종료
    @AfterEach
    void stop() {

        channel
                .close();
    }

    @Test
    @DisplayName("manifest 자산은 바로, Pack 자산은 허용 호스트로 https 리다이렉트 한 번 뒤 받음")
    void mapsKeysToReleaseAssets() {

        Published published = Publications
                .build(1);
        channel
                .publish(published);
        String release = FakeChannel.RELEASES + "/pack-" + Publications.PACK_ID;
        String asset = published
                .buildId() + "." + published
                        .hex() + ".pack";

        try (ReleaseChannelHandler handler = channel
                .handler(channel
                        .properties())) {
            assertArrayEquals(
                    published
                            .manifestBytes(),
                    get(
                            handler,
                            published
                                    .manifestKey(),
                            1024 * 1024,
                            S3Reply
                                    .ok()
                    )
            );
            assertArrayEquals(
                    published
                            .pack(),
                    get(
                            handler,
                            published
                                    .objectKey(),
                            published
                                    .pack().length,
                            S3Reply
                                    .ok()
                    )
            );
        }

        assertEquals(
                List
                        .of(
                                release + "/publication-1.json",
                                release + "/" + asset,
                                "/assets/" + asset
                        ),
                channel
                        .requests()
        );
    }

    @Test
    @DisplayName("없는 자산은 404 NoSuchKey, 그 밖의 오류 응답은 상태 코드만")
    void mapsMissingAndFailedAssets() {

        channel
                .error(
                        FakeChannel.RELEASES + "/pack-" + Publications.PACK_ID + "/publication-2.json",
                        503
                );

        try (ReleaseChannelHandler handler = channel
                .handler(channel
                        .properties())) {
            get(
                    handler,
                    "packs/" + Publications.PACK_ID + "/publications/1.json",
                    1024,
                    new S3Reply(
                            404,
                            "NoSuchKey"
                    )
            );
            get(
                    handler,
                    "packs/" + Publications.PACK_ID + "/publications/2.json",
                    1024,
                    new S3Reply(
                            503,
                            null
                    )
            );
        }
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {
            "asset host not allowed",
            "http",
            "second redirect",
            "no location"
    })
    @DisplayName("허용 호스트 밖, http, 두 번째 리다이렉트, Location 없음은 따라가지 않고 REDIRECT_REFUSED")
    void refusesRedirects(String refused) {

        String key = "packs/" + Publications.PACK_ID + "/publications/1.json";
        String path = FakeChannel.RELEASES + "/pack-" + Publications.PACK_ID + "/publication-1.json";
        String target = switch (refused) {
            case "http" -> "http://" + FakeChannel.HOST + ":1/assets/a";
            case "no location" -> null;
            default -> channel
                    .origin() + "/assets/a";
        };
        channel
                .redirect(
                        path,
                        target
                );
        channel
                .redirect(
                        "/assets/a",
                        channel
                                .origin() + "/assets/b"
                );
        channel
                .object(
                        "/assets/b",
                        new byte[] {1}
                );

        try (ReleaseChannelHandler handler = new ReleaseChannelHandler(
                channel
                        .properties(),
                FakeChannel.HOST,
                refused
                        .equals("asset host not allowed")
                                ? ReleaseChannelHandler.ASSET_HOSTS
                                : Set
                                        .of(FakeChannel.HOST)
        )) {
            assertEquals(
                    UpdateFailure.REDIRECT_REFUSED,
                    assertThrows(
                            PackUpdateException.class,
                            () -> get(
                                    handler,
                                    key,
                                    1024,
                                    S3Reply
                                            .ok()
                            )
                    )
                            .reason()
            );
        }

        assertEquals(
                refused
                        .equals("second redirect")
                                ? List
                                        .of(
                                                path,
                                                "/assets/a"
                                        )
                                : List
                                        .of(path),
                channel
                        .requests()
        );
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {
            "http://github.com/KangWooJu/DocLens/releases/download",
            "https://example.com/KangWooJu/DocLens/releases/download",
            "https://github.com/KangWooJu/DocLens/releases/download?tag=x",
            "https://user@github.com/KangWooJu/DocLens/releases/download",
            "github.com/KangWooJu/DocLens/releases/download"
    })
    @DisplayName("https://github.com이 아닌 채널 URL은 요청 전에 CONFIG_INVALID")
    void refusesAChannelOutsideGithub(String url) {

        try (ReleaseChannelHandler handler = new ReleaseChannelHandler(UpdateProperties
                .from(Map
                        .of(
                                "DOCLENS_CHANNEL_URL",
                                url
                        )))) {
            assertConfigInvalid(handler);
        }
    }

    @Test
    @DisplayName("채널 URL과 S3 버킷을 함께 주거나 잘못된 상한이면 요청 전에 CONFIG_INVALID")
    void refusesConflictingSettings() {

        try (ReleaseChannelHandler both = channel
                .handler(UpdateProperties
                        .from(Map
                                .of(
                                        "DOCLENS_CHANNEL_URL",
                                        channel
                                                .channelUrl(),
                                        "DOCLENS_S3_BUCKET",
                                        "doclens"
                                )));
                ReleaseChannelHandler timeout = channel
                        .handler(UpdateProperties
                                .from(Map
                                        .of(
                                                "DOCLENS_CHANNEL_URL",
                                                channel
                                                        .channelUrl(),
                                                "DOCLENS_UPDATE_TIMEOUT",
                                                "soon"
                                        )))) {
            assertConfigInvalid(both);
            assertConfigInvalid(timeout);
        }

        assertTrue(channel
                .requests()
                .isEmpty());
    }

    @Test
    @DisplayName("maxBytes보다 긴 본문은 maxBytes까지만 쓰고 TOO_LARGE")
    void refusesALongBody() {

        channel
                .object(
                        FakeChannel.RELEASES + "/pack-" + Publications.PACK_ID + "/publication-1.json",
                        new byte[200_000]
                );
        ByteArrayOutputStream sink = new ByteArrayOutputStream();

        try (ReleaseChannelHandler handler = channel
                .handler(channel
                        .properties())) {
            assertEquals(
                    UpdateFailure.TOO_LARGE,
                    assertThrows(
                            PackUpdateException.class,
                            () -> handler
                                    .get(
                                            "packs/" + Publications.PACK_ID + "/publications/1.json",
                                            sink,
                                            100_000,
                                            deadline()
                                    )
                    )
                            .reason()
            );
        }

        assertEquals(
                100_000,
                sink
                        .size()
        );
    }

    // 기대 응답을 확인한 GET 본문
    private static byte[] get(
            ReleaseChannelHandler handler,
            String key,
            long maxBytes,
            S3Reply expected
    ) {

        ByteArrayOutputStream body = new ByteArrayOutputStream();

        assertEquals(
                expected,
                handler
                        .get(
                                key,
                                body,
                                maxBytes,
                                deadline()
                        )
        );

        return body
                .toByteArray();
    }

    // 요청 없이 CONFIG_INVALID
    private static void assertConfigInvalid(ReleaseChannelHandler handler) {

        assertEquals(
                UpdateFailure.CONFIG_INVALID,
                assertThrows(
                        PackUpdateException.class,
                        () -> handler
                                .get(
                                        "packs/" + Publications.PACK_ID + "/publications/1.json",
                                        new ByteArrayOutputStream(),
                                        1024,
                                        deadline()
                                )
                )
                        .reason()
        );
    }

    // 지금부터 시험 상한까지
    private static long deadline() {

        return System
                .nanoTime() + TIMEOUT
                        .toNanos();
    }
}
