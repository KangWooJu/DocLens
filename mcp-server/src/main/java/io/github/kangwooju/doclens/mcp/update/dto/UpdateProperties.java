package io.github.kangwooju.doclens.mcp.update.dto;

import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import org.springframework.boot.convert.DurationStyle;

/**
 * Pack 갱신 설정, 프로세스 환경 변수 DOCLENS_S3_*, DOCLENS_PACKS, DOCLENS_UPDATE_TIMEOUT에서만 읽음
 * 작업 디렉터리의 설정 파일이 S3 endpoint나 대상을 바꾸지 못하도록 Spring Environment는 쓰지 않음
 * bucket이 없으면 갱신 꺼짐
 */
public record UpdateProperties(
        S3 s3,
        Update update,
        List<String> packs
) {

    /** 갱신 전체 상한 기본값 */
    public static final Duration DEFAULT_TIMEOUT = Duration
            .ofSeconds(60);

    /** packs 불변 사본, 빈 값 제거 */
    public UpdateProperties {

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
                new Update(timeout == null
                        ? DEFAULT_TIMEOUT
                        : DurationStyle
                                .detectAndParse(timeout)),
                packs == null
                        ? List
                                .of()
                        : Arrays
                                .asList(packs
                                        .split(","))
        );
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

    /** 갱신 전체 상한, 잠금 대기 포함 */
    public record Update(
            Duration timeout
    ) {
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
