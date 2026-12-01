package io.github.kangwooju.doclens.mcp.update.dto;

import java.time.Duration;
import java.util.List;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Pack 갱신 설정, 환경 변수 DOCLENS_S3_*, DOCLENS_PACKS, DOCLENS_UPDATE_TIMEOUT의 느슨한 바인딩
 * bucket이 없으면 갱신 꺼짐
 */
@ConfigurationProperties("doclens")
public record UpdateProperties(
        @DefaultValue S3 s3,
        @DefaultValue Update update,
        List<String> packs
) {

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
            @DefaultValue("60s") Duration timeout
    ) {
    }
}
