package io.github.kangwooju.doclens.maintenance.helper;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;

/**
 * src/main/resources/sql 아래 SQL 파일 읽기
 */
public final class SqlFiles {

    // 인스턴스 없음
    private SqlFiles() {
    }

    /** sql/이름.sql 내용 */
    public static String read(String name) {

        try (InputStream input = SqlFiles.class
                .getResourceAsStream("/sql/" + name + ".sql")) {
            if (input == null) {
                throw new IllegalStateException("missing sql/" + name + ".sql");
            }

            return new String(
                    input
                            .readAllBytes(),
                    StandardCharsets.UTF_8
            );
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }
}
