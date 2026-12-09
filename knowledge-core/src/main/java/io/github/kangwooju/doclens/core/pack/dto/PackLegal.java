package io.github.kangwooju.doclens.core.pack.dto;

import java.util.List;
import java.util.Map;

import io.github.kangwooju.doclens.core.pack.support.Require;

/**
 * Pack 메타 출처 기록, 값은 canonical JSON으로 저장
 * sources는 출처 버전마다 한 항목, licenses는 라이선스 전문, 나머지는 처리 설정 고정 문구
 */
public record PackLegal(
        List<Map<String, Object>> sources,
        List<Map<String, Object>> licenses,
        String legalDigest,
        String modifications,
        String disclaimer
) {

    /** 필수 문구 검사와 목록 불변 사본 */
    public PackLegal {

        Require
                .text(
                        legalDigest,
                        "legalDigest"
                );
        Require
                .text(
                        modifications,
                        "modifications"
                );
        Require
                .text(
                        disclaimer,
                        "disclaimer"
                );
        sources = sources
                .stream()
                .map(Map::copyOf)
                .toList();
        licenses = licenses
                .stream()
                .map(Map::copyOf)
                .toList();
    }
}
