package io.github.kangwooju.doclens.pipeline.pack.helper;

import lombok.extern.slf4j.Slf4j;

/**
 * 측정 하네스가 읽는 단계 로그 한 줄씩
 * `stage=<이름> buildId=<id> start`와 `stage=<이름> buildId=<id> end ms=<n><덧붙일 값>`
 */
@Slf4j
public final class StageLogHelper {

    private StageLogHelper() {
    }

    /** 단계 시작 로그 뒤 시작 시각(ns) */
    public static long stageStart(
            String stage,
            Object buildId
    ) {

        log
                .info(
                        "stage={} buildId={} start",
                        stage,
                        buildId
                );

        return System
                .nanoTime();
    }

    /** 단계 끝 로그, 걸린 ms와 덧붙일 값(앞에 공백 포함, 없으면 빈 문자열) */
    public static void stageEnd(
            String stage,
            Object buildId,
            long started,
            String detail
    ) {

        log
                .info(
                        "stage={} buildId={} end ms={}{}",
                        stage,
                        buildId,
                        (System
                                .nanoTime() - started) / 1_000_000,
                        detail
                );
    }
}
