package io.github.kangwooju.doclens.maintenance.config;

import java.util.Map;

/**
 * 프로세스 환경 변수에서만 읽는 연결 설정, 비어 있으면 그 값을 쓰는 명령이 실패
 */
public record Settings(
        String dbUrl,
        String dbUser,
        String dbPassword,
        String drillDbUrl,
        String s3Bucket,
        String s3Region,
        String s3Profile,
        String s3Endpoint
) {

    /** DOCLENS_ 환경 변수 */
    public static Settings from(Map<String, String> env) {

        return new Settings(
                env
                        .getOrDefault(
                                "DOCLENS_DB_URL",
                                ""
                        ),
                env
                        .getOrDefault(
                                "DOCLENS_DB_USER",
                                ""
                        ),
                env
                        .getOrDefault(
                                "DOCLENS_DB_PASSWORD",
                                ""
                        ),
                env
                        .getOrDefault(
                                "DOCLENS_DRILL_DB_URL",
                                ""
                        ),
                env
                        .getOrDefault(
                                "DOCLENS_S3_BUCKET",
                                ""
                        ),
                env
                        .getOrDefault(
                                "DOCLENS_S3_REGION",
                                ""
                        ),
                env
                        .getOrDefault(
                                "DOCLENS_S3_PROFILE",
                                ""
                        ),
                env
                        .getOrDefault(
                                "DOCLENS_S3_ENDPOINT",
                                ""
                        )
        );
    }
}
