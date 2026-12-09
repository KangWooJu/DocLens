package io.github.kangwooju.doclens.maintenance.dto;

/**
 * stdout에 쓸 결과 문서와 일치 여부, 불일치면 종료 코드 1
 */
public record CommandOutcome(
        Object report,
        boolean match
) {
}
