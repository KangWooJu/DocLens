package io.github.kangwooju.doclens.maintenance.dto;

/**
 * status 파일 모드 stdout 문서, 완성 파일 절대 경로
 */
public record StatusFileReport(
        String command,
        String file
) {
}
