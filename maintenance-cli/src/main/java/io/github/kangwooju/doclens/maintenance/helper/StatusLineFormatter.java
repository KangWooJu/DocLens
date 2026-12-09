package io.github.kangwooju.doclens.maintenance.helper;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

import io.github.kangwooju.doclens.maintenance.dto.StatusRow;

/**
 * StatusRow 한 개의 TAB 구분 줄, 줄 끝 LF는 쓰는 쪽이 붙임
 * 값에 TAB, LF, CR이 있으면 실패해서 줄 수가 항상 행 수와 같음
 */
public final class StatusLineFormatter {

    // UTC, 소수 6자리 고정
    private static final DateTimeFormatter TIME = DateTimeFormatter
            .ofPattern(
                    "uuuu-MM-dd'T'HH:mm:ss.SSSSSS'Z'",
                    Locale.ROOT
            )
            .withZone(ZoneOffset.UTC);

    // NULL 값 표시
    private static final String NONE = "-";

    // 인스턴스 없음
    private StatusLineFormatter() {
    }

    /** 열 개 필드의 TAB 구분 줄 */
    public static String format(StatusRow row) {

        return String
                .join(
                        "\t",
                        field(row
                                .buildId()
                                .toString()),
                        field(row
                                .stage()),
                        Integer
                                .toString(row
                                        .itemCount()),
                        Long
                                .toString(row
                                        .byteCount()),
                        field(row
                                .outputDigest()),
                        time(row
                                .receiptAt()),
                        field(row
                                .packId()),
                        field(row
                                .status()),
                        row
                                .publicationSequence() == null ? NONE : Long
                                        .toString(row
                                                .publicationSequence()),
                        row
                                .publishedAt() == null ? NONE : time(row
                                        .publishedAt())
                );
    }

    // 구분 문자가 없는 문자열 값
    private static String field(String value) {

        if (value
                .indexOf('\t') >= 0 || value
                        .indexOf('\n') >= 0 || value
                                .indexOf('\r') >= 0) {
            throw new IllegalStateException("status field contains TAB, LF or CR: " + value);
        }

        return value;
    }

    // UTC 시각 문자열
    private static String time(Instant instant) {

        return TIME
                .format(instant);
    }
}
