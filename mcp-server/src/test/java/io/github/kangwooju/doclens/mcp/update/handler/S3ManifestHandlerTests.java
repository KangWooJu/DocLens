package io.github.kangwooju.doclens.mcp.update.handler;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import io.github.kangwooju.doclens.mcp.update.FakeS3;
import io.github.kangwooju.doclens.mcp.update.UpdateRig;
import io.github.kangwooju.doclens.mcp.update.dto.UpdateProperties;
import io.github.kangwooju.doclens.mcp.update.exception.PackUpdateException;
import io.github.kangwooju.doclens.mcp.update.type.UpdateFailure;
import software.amazon.awssdk.services.s3.S3ServiceClientConfiguration;

/** S3 GET Handler의 client 구성과 읽기 상한 시험 */
@DisplayName("S3 manifest Handler")
class S3ManifestHandlerTests {

    private FakeS3 s3;

    // 시험마다 새 가짜 S3
    @BeforeEach
    void start() throws IOException {

        s3 = new FakeS3();
    }

    // 가짜 S3 종료
    @AfterEach
    void stop() {

        s3
                .close();
    }

    @Test
    @DisplayName("endpoint를 주지 않으면 리전 S3 endpoint를 코드로 고정, aws.endpointUrlS3와 aws.profile은 무시, 기본 profile은 DOCLENS_S3_PROFILE")
    void pinsTheAwsEndpointAndProfile() {

        String endpoint = System
                .getProperty("aws.endpointUrlS3");
        String profile = System
                .getProperty("aws.profile");
        System
                .setProperty(
                        "aws.endpointUrlS3",
                        s3
                                .endpoint()
                );
        System
                .setProperty(
                        "aws.profile",
                        "other"
                );

        try (S3ManifestHandler handler = new S3ManifestHandler(new UpdateProperties(
                new UpdateProperties.S3(
                        FakeS3.BUCKET,
                        "ap-northeast-2",
                        FakeS3.PROFILE,
                        null
                ),
                null,
                new UpdateProperties.Update(Duration
                        .ofSeconds(10)),
                List
                        .of()
        ))) {
            S3ServiceClientConfiguration configuration = handler
                    .client()
                    .serviceClientConfiguration();

            assertEquals(
                    Optional
                            .of(URI
                                    .create("https://s3.ap-northeast-2.amazonaws.com")),
                    configuration
                            .endpointOverride()
            );
            assertEquals(
                    FakeS3.PROFILE,
                    configuration
                            .overrideConfiguration()
                            .defaultProfileName()
                            .orElseThrow()
            );
        } finally {
            restore(
                    "aws.endpointUrlS3",
                    endpoint
            );
            restore(
                    "aws.profile",
                    profile
            );
        }
    }

    @Test
    @DisplayName("자격이 없는 profile은 요청 전에 CONFIG_INVALID")
    void refusesAProfileWithoutCredentials() {

        try (S3ManifestHandler handler = new S3ManifestHandler(new UpdateProperties(
                new UpdateProperties.S3(
                        FakeS3.BUCKET,
                        "us-east-1",
                        "missing-profile",
                        s3
                                .endpoint()
                ),
                null,
                new UpdateProperties.Update(Duration
                        .ofSeconds(10)),
                List
                        .of()
        ))) {
            assertEquals(
                    UpdateFailure.CONFIG_INVALID,
                    assertThrows(
                            PackUpdateException.class,
                            () -> handler
                                    .get(
                                            "packs/x/publications/1.json",
                                            new ByteArrayOutputStream(),
                                            1024,
                                            deadline()
                                    )
                    )
                            .reason()
            );
        }

        assertTrue(s3
                .requests()
                .isEmpty());
    }

    @Test
    @DisplayName("취소(interrupt)된 스레드는 요청 없이 바로 TIMEOUT")
    void stopsAtOnceWhenInterrupted() {

        try (S3ManifestHandler handler = handler()) {
            Thread
                    .currentThread()
                    .interrupt();

            assertEquals(
                    UpdateFailure.TIMEOUT,
                    assertThrows(
                            PackUpdateException.class,
                            () -> handler
                                    .get(
                                            "packs/x/publications/1.json",
                                            new ByteArrayOutputStream(),
                                            1024,
                                            deadline()
                                    )
                    )
                            .reason()
            );
        } finally {
            Thread
                    .interrupted();
        }

        assertTrue(s3
                .requests()
                .isEmpty());
    }

    @Test
    @DisplayName("본문이 maxBytes보다 길면 maxBytes + 1에서 끊고 TOO_LARGE, sink에는 maxBytes까지만(읽기 버퍼보다 큰 상한)")
    void cutsALongBodyAfterMaxBytes() {

        s3
                .object(
                        "packs/x/long.pack",
                        new byte[300_000]
                );
        ByteArrayOutputStream sink = new ByteArrayOutputStream();

        try (S3ManifestHandler handler = handler()) {
            assertEquals(
                    UpdateFailure.TOO_LARGE,
                    assertThrows(
                            PackUpdateException.class,
                            () -> handler
                                    .get(
                                            "packs/x/long.pack",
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

    // 10초 뒤 상한
    private static long deadline() {

        return System
                .nanoTime() + Duration
                        .ofSeconds(10)
                        .toNanos();
    }

    // 시스템 속성 되돌리기
    private static void restore(
            String name,
            String value
    ) {

        if (value == null) {
            System
                    .clearProperty(name);
        } else {
            System
                    .setProperty(
                            name,
                            value
                    );
        }
    }

    // 가짜 S3를 가리키는 Handler
    private S3ManifestHandler handler() {

        return new S3ManifestHandler(UpdateRig
                .properties(
                        s3,
                        Duration
                                .ofSeconds(10)
                ));
    }
}
