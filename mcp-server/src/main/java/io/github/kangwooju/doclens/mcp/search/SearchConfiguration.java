package io.github.kangwooju.doclens.mcp.search;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import io.github.kangwooju.doclens.core.embedding.dto.EmbeddingContract;
import io.github.kangwooju.doclens.embedding.onnx.EmbeddingContracts;
import io.github.kangwooju.doclens.mcp.global.cache.CacheDirectory;
import io.github.kangwooju.doclens.mcp.search.dto.SearchProperties;
import lombok.extern.slf4j.Slf4j;

/** 검색 방식 설정 구성, 값은 프로세스 환경 변수에서만 읽음 */
@Slf4j
@Configuration
public class SearchConfiguration {

    /** 배포 계약 대신 읽을 계약 JSON 경로 시스템 속성, 작은 시험 모델을 쓰는 자식 JVM 시험 전용 */
    public static final String CONTRACT_PROPERTY = "doclens.embedding.contract";

    // 프로세스 환경 변수 기준 검색 설정, 모르는 검색 방식은 BM25로
    @Bean
    SearchProperties searchProperties(CacheDirectory cacheDirectory) {

        SearchProperties properties = SearchProperties
                .from(
                        System
                                .getenv(),
                        cacheDirectory
                                .root(),
                        contract()
                );

        if (properties
                .invalidMode() != null) {
            log
                    .warn(
                            "unknown {} value {}, using bm25",
                            SearchProperties.MODE_VARIABLE,
                            properties
                                    .invalidMode()
                    );
        }

        return properties;
    }

    // 시스템 속성이 가리키는 계약 JSON, 없으면 배포 모델 계약
    private static EmbeddingContract contract() {

        String path = System
                .getProperty(CONTRACT_PROPERTY);

        if (path == null) {
            return EmbeddingContracts
                    .multilingualE5Small();
        }

        try (InputStream input = Files
                .newInputStream(Path
                        .of(path))) {
            return EmbeddingContracts
                    .read(input);
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }
}
