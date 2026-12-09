package io.github.kangwooju.doclens.mcp.update.dto;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** 환경 변수에서 읽는 Pack 갱신 설정 시험 */
@DisplayName("Pack 갱신 설정")
class UpdatePropertiesTests {

    @Test
    @DisplayName("DOCLENS_S3_*와 DOCLENS_PACKS를 읽고 빈 값과 공백은 없음으로")
    void readsTheEnvironment() {

        UpdateProperties properties = UpdateProperties
                .from(Map
                        .of(
                                "DOCLENS_S3_BUCKET",
                                " doclens ",
                                "DOCLENS_S3_REGION",
                                "ap-northeast-2",
                                "DOCLENS_S3_PROFILE",
                                "doclens-mcp",
                                "DOCLENS_S3_ENDPOINT",
                                " ",
                                "DOCLENS_PACKS",
                                "spring-boot-4.1.2, spring-framework-7.0.0,,"
                        ));

        assertEquals(
                new UpdateProperties.S3(
                        "doclens",
                        "ap-northeast-2",
                        "doclens-mcp",
                        null
                ),
                properties
                        .s3()
        );
        assertEquals(
                List
                        .of(
                                "spring-boot-4.1.2",
                                "spring-framework-7.0.0"
                        ),
                properties
                        .packs()
        );
        assertEquals(
                UpdateProperties.DEFAULT_TIMEOUT,
                properties
                        .update()
                        .timeout()
        );
        assertNull(properties
                .update()
                .invalidValue());
        assertFalse(UpdateProperties
                .from(Map
                        .of())
                .s3()
                .enabled());
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource({
            "60,60",
            "2m,120",
            "1500ms,1",
            "PT5S,5"
    })
    @DisplayName("DOCLENS_UPDATE_TIMEOUT은 단위가 없으면 초, 단위와 ISO-8601도 허용")
    void readsTheTimeoutInSeconds(
            String value,
            long seconds
    ) {

        assertEquals(
                Duration
                        .ofSeconds(seconds),
                UpdateProperties
                        .from(Map
                                .of(
                                        "DOCLENS_UPDATE_TIMEOUT",
                                        value
                                ))
                        .update()
                        .timeout()
                        .withNanos(0)
        );
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {
            "soon",
            "0",
            "-5s"
    })
    @DisplayName("잘못된 DOCLENS_UPDATE_TIMEOUT은 기동을 막지 않고 기본 상한과 잘못된 값 기록")
    void keepsTheDefaultForAnInvalidTimeout(String value) {

        UpdateProperties.Update update = UpdateProperties
                .from(Map
                        .of(
                                "DOCLENS_UPDATE_TIMEOUT",
                                value
                        ))
                .update();

        assertEquals(
                UpdateProperties.DEFAULT_TIMEOUT,
                update
                        .timeout()
        );
        assertEquals(
                value,
                update
                        .invalidValue()
        );
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {
            "https://github.com/KangWooJu/DocLens/releases/download",
            "https://github.com/KangWooJu/DocLens/releases/download/",
            " https://github.com/KangWooJu/DocLens/releases/download/ "
    })
    @DisplayName("DOCLENS_CHANNEL_URL은 공백과 끝의 / 하나를 떼서 같은 채널, 채널만 있어도 갱신 켜짐")
    void normalizesTheChannelUrl(String value) {

        UpdateProperties properties = UpdateProperties
                .from(Map
                        .of(
                                "DOCLENS_CHANNEL_URL",
                                value
                        ));

        assertEquals(
                "https://github.com/KangWooJu/DocLens/releases/download",
                properties
                        .channelUrl()
        );
        assertTrue(properties
                .enabled());
        assertFalse(properties
                .s3()
                .enabled());
    }

    @Test
    @DisplayName("버킷도 채널 URL도 없으면 갱신 꺼짐")
    void disablesUpdatesWithoutASource() {

        UpdateProperties properties = UpdateProperties
                .from(Map
                        .of());

        assertNull(properties
                .channelUrl());
        assertFalse(properties
                .enabled());
    }
}
