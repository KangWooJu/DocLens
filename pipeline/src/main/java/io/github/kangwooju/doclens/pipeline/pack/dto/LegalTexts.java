package io.github.kangwooju.doclens.pipeline.pack.dto;

/** Build 처리 설정 preimage pack 블록의 법적 고정본 요약값과 고정 문구 */
public record LegalTexts(
        String legalDigest,
        String modifications,
        String disclaimer
) {
}
