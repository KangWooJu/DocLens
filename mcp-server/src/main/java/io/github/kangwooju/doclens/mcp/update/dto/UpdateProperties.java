package io.github.kangwooju.doclens.mcp.update.dto;

import java.time.Duration;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import org.springframework.boot.convert.DurationStyle;

/**
 * Pack 갱신 설정, 프로세스 환경 변수 DOCLENS_S3_*, DOCLENS_CHANNEL_URL, DOCLENS_PACKS, DOCLENS_UPDATE_TIMEOUT에서만 읽음
 * 작업 디렉터리의 설정 파일이 S3 endpoint나 대상을 바꾸지 못하도록 Spring Environment는 쓰지 않음
 * bucket과 채널 URL이 모두 없으면 갱신 꺼짐, channelUrl은 끝의 / 하나를 뗀 값
 */
public record UpdateProperties(
        S3 s3,
        String channelUrl,
        Update update,
        List<String> packs
) {

    /** 갱신 전체 상한 기본값 */
    public static final Duration DEFAULT_TIMEOUT = Duration
            .ofSeconds(60);

    /** 채널 URL 끝의 / 하나 제거, packs 불변 사본과 빈 값 제거 */
    public UpdateProperties {

        channelUrl = channelUrl != null && channelUrl
                .endsWith("/")
                        ? channelUrl
                                .substring(
                                        0,
                                        channelUrl
                                                .length() - 1
                                )
                        : channelUrl;
        packs = packs == null
                ? List
                        .of()
                : packs
                        .stream()
                        .map(String::strip)
                        .filter(pack -> !pack
                                .isEmpty())
                        .toList();
    }

    /** 환경 변수 지도에서 읽은 설정, 빈 값은 없음 */
    public static UpdateProperties from(Map<String, String> environment) {

        String packs = value(
                environment,
                "DOCLENS_PACKS"
        );
        String timeout = value(
                environment,
                "DOCLENS_UPDATE_TIMEOUT"
        );

        return new UpdateProperties(
                new S3(
                        value(
                                environment,
                                "DOCLENS_S3_BUCKET"
                        ),
                        value(
                                environment,
                                "DOCLENS_S3_REGION"
                        ),
                        value(
                                environment,
                                "DOCLENS_S3_PROFILE"
                        ),
                        value(
                                environment,
                                "DOCLENS_S3_ENDPOINT"
                        )
                ),
                value(
                        environment,
                        "DOCLENS_CHANNEL_URL"
                ),
                Update
                        .parse(timeout),
                packs == null
                        ? List
                                .of()
                        : Arrays
                                .asList(packs
                                        .split(","))
        );
    }

    /** S3 버킷이나 공개 채널 중 하나라도 있으면 갱신 켜짐 */
    public boolean enabled() {

        return channelUrl != null || s3
                .enabled();
    }

    /** S3 연결 설정, endpoint는 S3 호환 서버용 선택 값 */
    public record S3(
            String bucket,
            String region,
            String profile,
            String endpoint
    ) {

        /** bucket을 준 경우만 갱신 켜짐 */
        public boolean enabled() {

            return bucket != null && !bucket
                    .isBlank();
        }
    }

    /** 갱신 전체 상한(잠금 대기 포함), invalidValue는 읽지 못한 DOCLENS_UPDATE_TIMEOUT 값(정상이면 null) */
    public record Update(
            Duration timeout,
            String invalidValue
    ) {

        /** 정상 상한 */
        public Update(Duration timeout) {

            this(
                    timeout,
                    null
            );
        }

        /** 환경 변수 값, 없으면 기본값, 단위가 없으면 초, 읽지 못하거나 0 이하면 기본값과 잘못된 값 기록 */
        public static Update parse(String value) {

            if (value == null) {
                return new Update(DEFAULT_TIMEOUT);
            }

            try {
                Duration timeout = DurationStyle
                        .detectAndParse(
                                value,
                                ChronoUnit.SECONDS
                        );

                if (timeout
                        .isPositive()) {
                    return new Update(timeout);
                }
            } catch (IllegalArgumentException exception) {
                // 아래에서 잘못된 값으로 기록
            }

            return new Update(
                    DEFAULT_TIMEOUT,
                    value
            );
        }
    }

    // 공백을 뺀 환경 변수 값, 없거나 비면 null
    private static String value(
            Map<String, String> environment,
            String name
    ) {

        String value = environment
                .get(name);

        return value == null || value
                .isBlank()
                ? null
                : value
                        .strip();
    }
}
