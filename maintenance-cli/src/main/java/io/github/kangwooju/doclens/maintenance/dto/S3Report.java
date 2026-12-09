package io.github.kangwooju.doclens.maintenance.dto;

import java.util.List;

/**
 * s3 모드 결과, Pack별 DB 최고 발행 번호와 S3 GET probe 결과
 */
public record S3Report(
        String command,
        String mode,
        String runDir,
        boolean match,
        List<PackProbe> packs
) {

    /** Pack 하나의 비교, S3 값은 DB 번호 객체가 없으면 null */
    public record PackProbe(
            String packId,
            long database,
            Long s3,
            String databaseBuildId,
            String s3BuildId,
            boolean match
    ) {
    }
}
