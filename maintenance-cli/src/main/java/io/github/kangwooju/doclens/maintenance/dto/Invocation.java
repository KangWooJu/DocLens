package io.github.kangwooju.doclens.maintenance.dto;

import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import io.github.kangwooju.doclens.maintenance.exception.UsageException;

/**
 * 형식 검사를 마친 명령 한 번, 명령 이름과 옵션 이름별 값
 */
public record Invocation(
        String command,
        Map<String, String> options
) {

    private static final Map<String, Set<String>> OPTIONS = Map
            .of(
                    "migrate",
                    Set
                            .of("release"),
                    "status",
                    Set
                            .of(
                                    "as-of",
                                    "days",
                                    "page-size",
                                    "report-date",
                                    "window-days",
                                    "out"
                            ),
                    "drill compare",
                    Set
                            .of(
                                    "mode",
                                    "out"
                            ),
                    "check acl",
                    Set
                            .of()
            );

    /** 명령 단어와 옵션 이름별 값 목록에서 만든 호출, 모르는 명령이나 옵션, 중복, 빈 값이면 UsageException */
    public static Invocation of(
            List<String> words,
            Map<String, List<String>> options
    ) {

        String command = String
                .join(
                        " ",
                        words
                );
        Set<String> allowed = OPTIONS
                .get(command);

        if (allowed == null) {
            throw new UsageException("unknown command '" + command + "', expected migrate, status, drill compare or check acl");
        }

        Map<String, String> values = new HashMap<>();

        for (Map.Entry<String, List<String>> option : options
                .entrySet()) {
            String name = option
                    .getKey();
            List<String> given = option
                    .getValue();

            if (!allowed
                    .contains(name)) {
                throw new UsageException("unknown option --" + name + " for " + command);
            }

            if (given
                    .size() != 1 || given
                            .get(0)
                            .isEmpty()) {
                throw new UsageException("option --" + name + " needs exactly one non-empty value");
            }

            values
                    .put(
                            name,
                            given
                                    .get(0)
                    );
        }

        return new Invocation(
                command,
                Map
                        .copyOf(values)
        );
    }

    /** 필수 옵션 값, 없으면 UsageException */
    public String required(String name) {

        String value = options
                .get(name);

        if (value == null) {
            throw new UsageException("missing option --" + name);
        }

        return value;
    }

    /** 범위 안 정수 옵션, 없으면 기본값 */
    public int number(
            String name,
            int fallback,
            int min,
            int max
    ) {

        String value = options
                .get(name);

        if (value == null) {
            return fallback;
        }

        try {
            int number = Integer
                    .parseInt(value);

            if (number < min || number > max) {
                throw new UsageException("--" + name + " must be between " + min + " and " + max);
            }

            return number;
        } catch (NumberFormatException exception) {
            throw new UsageException("--" + name + " is not a number: " + value);
        }
    }

    /** ISO-8601 instant 옵션, 없으면 기본값 */
    public Instant instant(
            String name,
            Instant fallback
    ) {

        String value = options
                .get(name);

        if (value == null) {
            return fallback;
        }

        try {
            return Instant
                    .parse(value);
        } catch (DateTimeParseException exception) {
            throw new UsageException("--" + name + " is not an ISO-8601 instant: " + value);
        }
    }

    /** yyyy-MM-dd 날짜 필수 옵션 */
    public LocalDate date(String name) {

        String value = required(name);

        try {
            return LocalDate
                    .parse(value);
        } catch (DateTimeParseException exception) {
            throw new UsageException("--" + name + " is not a yyyy-MM-dd date: " + value);
        }
    }

    /** 옵션이 주어졌는지 여부 */
    public boolean has(String name) {

        return options
                .containsKey(name);
    }

    /** 허용 값 중 하나인 필수 옵션 */
    public String choice(
            String name,
            Set<String> allowed
    ) {

        String value = required(name);

        if (!allowed
                .contains(value)) {
            throw new UsageException("--" + name + " must be one of " + allowed);
        }

        return value;
    }
}
