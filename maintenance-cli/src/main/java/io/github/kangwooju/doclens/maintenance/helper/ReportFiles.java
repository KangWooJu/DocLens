package io.github.kangwooju.doclens.maintenance.helper;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/**
 * 다 쓴 .part 파일을 같은 폴더의 완성 이름으로 원자적 이동
 */
public final class ReportFiles {

    // 인스턴스 없음
    private ReportFiles() {
    }

    /** part를 target으로 이동, part가 없고 target이 있으면 이미 끝난 이동 */
    public static void publish(
            Path part,
            Path target
    ) {

        if (!Files
                .exists(part)) {
            if (Files
                    .exists(target)) {
                return;
            }

            throw new IllegalStateException("neither " + part + " nor " + target + " exists");
        }

        try {
            Files
                    .move(
                            part,
                            target,
                            StandardCopyOption.ATOMIC_MOVE
                    );
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }
}
