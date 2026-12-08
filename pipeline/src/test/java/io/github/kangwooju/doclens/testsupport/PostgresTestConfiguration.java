package io.github.kangwooju.doclens.testsupport;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * 시험용 PostgreSQL 17 + pgvector 컨테이너 연결, compose와 같은 digest 고정 이미지
 * pipeline component scan 밖 패키지라 자식 JVM 시험에서 자동으로 뜨지 않음
 */
@TestConfiguration(proxyBeanMethods = false)
public class PostgresTestConfiguration {

    /** compose.yaml postgres와 같은 이미지 */
    public static final String IMAGE = "pgvector/pgvector:0.8.7-pg17-trixie@sha256:89947206f52eac3a9df9b663df7e76987cbdc623be6576b3a524953d568700d7";

    // 시험 컨텍스트가 공유하는 PostgreSQL 17 + pgvector 컨테이너
    @Bean
    @ServiceConnection
    PostgreSQLContainer postgres() {

        return new PostgreSQLContainer(DockerImageName
                .parse(IMAGE)
                .asCompatibleSubstituteFor("postgres"));
    }
}
