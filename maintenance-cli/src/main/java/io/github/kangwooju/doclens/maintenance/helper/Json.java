package io.github.kangwooju.doclens.maintenance.helper;

import tools.jackson.databind.json.JsonMapper;

/**
 * 결과 문서와 S3 발행 객체에 쓰는 공용 JSON mapper
 */
public final class Json {

    /** 기본 설정 mapper, null 필드 포함 */
    public static final JsonMapper MAPPER = JsonMapper
            .builder()
            .build();

    // 인스턴스 없음
    private Json() {
    }
}
