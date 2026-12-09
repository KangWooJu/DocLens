package io.github.kangwooju.doclens.maintenance.dto;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;

/**
 * status 파일 모드 요청, 보고 날짜와 창 일수, 절대 경로 출력 폴더
 * 창은 [보고 다음 날 00:00Z - 창 일수, 보고 다음 날 00:00Z)
 */
public record StatusFileRequest(
        LocalDate reportDate,
        int windowDays,
        Path out
) {

    /** 창 끝, 포함하지 않음 */
    public Instant windowTo() {

        return reportDate
                .plusDays(1)
                .atStartOfDay(ZoneOffset.UTC)
                .toInstant();
    }

    /** 창 시작, 포함 */
    public Instant windowFrom() {

        return windowTo()
                .minus(Duration
                        .ofDays(windowDays));
    }

    /** 쓰는 중인 고정 경로 파일 */
    public Path partFile() {

        return out
                .resolve(baseName() + ".part");
    }

    /** 완성 뒤 이름을 바꾼 보고 파일 */
    public Path finalFile() {

        return out
                .resolve(baseName() + ".tsv");
    }

    // status-보고 날짜-창 일수
    private String baseName() {

        return "status-" + reportDate + "-" + windowDays;
    }
}
