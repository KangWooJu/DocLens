package io.github.kangwooju.doclens.maintenance.testsupport;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * 시험이 쓰는 저장소 파일 위치, Gradle이 넘기는 시스템 속성 기준
 */
public final class RepoFiles {

    // 인스턴스 없음
    private RepoFiles() {
    }

    /** 저장소 루트, migrate --release 값으로도 씀 */
    public static Path root() {

        return Path
                .of(required("doclens.repoRoot"));
    }

    /** 후보 브랜치의 실행 jar */
    public static Path cliJar() {

        Path jar = Path
                .of(required("doclens.maint.jar"));

        if (!Files
                .isRegularFile(jar)) {
            throw new IllegalStateException("no CLI jar at " + jar + ", the candidate branch builds it with bootJar");
        }

        return jar;
    }

    /** 배포용 bootstrap.sql */
    public static Path bootstrapSql() {

        return root()
                .resolve("deploy/aws/postgres/bootstrap.sql");
    }

    /** 읽기 전용 운영 역할 grant 스크립트 */
    public static Path opsRoGrantSql() {

        return root()
                .resolve("deploy/aws/postgres/ops-ro-grant.sql");
    }

    /** Spring Batch arm 역할과 batch 스키마 grant 스크립트 */
    public static Path opsBatchGrantSql() {

        return root()
                .resolve("deploy/aws/postgres/ops-batch-grant.sql");
    }

    // 비어 있으면 IllegalStateException인 시스템 속성 값
    private static String required(String name) {

        String value = System
                .getProperty(name);

        if (value == null || value
                .isBlank()) {
            throw new IllegalStateException("system property " + name + " is not set");
        }

        return value;
    }
}
