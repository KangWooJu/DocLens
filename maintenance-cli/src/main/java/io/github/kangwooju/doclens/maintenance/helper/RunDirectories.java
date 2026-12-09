package io.github.kangwooju.doclens.maintenance.helper;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;

import org.springframework.stereotype.Component;

import lombok.RequiredArgsConstructor;
import tools.jackson.databind.json.JsonMapper;

/**
 * drill compare 실행마다 새로 만드는 시각 이름 폴더와 그 안 JSON 파일
 */
@Component
@RequiredArgsConstructor
public class RunDirectories {

    // drill-20261209T031500123Z 형식, UTC
    private static final DateTimeFormatter NAME = DateTimeFormatter
            .ofPattern("'drill-'uuuuMMdd'T'HHmmssSSS'Z'")
            .withZone(ZoneOffset.UTC);

    private final JsonMapper jsonMapper;

    /** out 아래 새 실행 폴더, 이미 있으면 실패 */
    public Path create(Path out) {

        try {
            Files
                    .createDirectories(out);

            return Files
                    .createDirectory(out
                            .resolve(NAME
                                    .format(Instant
                                            .now())))
                    .toAbsolutePath();
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }

    /** 실행 폴더 안 JSON 파일 하나 */
    public void write(
            Path runDir,
            String fileName,
            Object value
    ) {

        jsonMapper
                .writeValue(
                        runDir
                                .resolve(fileName)
                                .toFile(),
                        value
                );
    }
}
