package io.github.kangwooju.doclens.maintenance.testsupport;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * CLI 한 번 실행 결과, 종료 코드, 출력, 시작과 작업 시간(ms)
 */
public record CliResult(
        int exitCode,
        String stdout,
        String stderr,
        long startupMillis,
        long workMillis
) {

    private static final JsonMapper JSON = JsonMapper
            .builder()
            .build();

    /** stdout JSON 문서 */
    public JsonNode json() {

        return JSON
                .readTree(stdout);
    }

    /** 실패 메시지용 요약 */
    public String describe() {

        return "exit " + exitCode + "\nstdout: " + stdout + "\nstderr: " + stderr;
    }
}
