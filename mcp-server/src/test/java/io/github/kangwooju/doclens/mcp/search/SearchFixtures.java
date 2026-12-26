package io.github.kangwooju.doclens.mcp.search;

import java.nio.file.Path;
import java.time.Duration;

import io.github.kangwooju.doclens.embedding.onnx.fixture.TinyE5Fixture;
import io.github.kangwooju.doclens.mcp.global.cache.CacheDirectory;
import io.github.kangwooju.doclens.mcp.pack.PackInstalls;
import io.github.kangwooju.doclens.mcp.pack.policy.VersionOrderPolicy;
import io.github.kangwooju.doclens.mcp.pack.service.InstalledPackService;
import io.github.kangwooju.doclens.mcp.pack.store.InstalledPackStore;
import io.github.kangwooju.doclens.mcp.pack.store.InstalledPackStore.PackSnapshot;
import io.github.kangwooju.doclens.mcp.search.converter.HeadingPathConverter;
import io.github.kangwooju.doclens.mcp.search.converter.SearchTermsConverter;
import io.github.kangwooju.doclens.mcp.search.converter.SourceMapConverter;
import io.github.kangwooju.doclens.mcp.search.dto.SearchProperties;
import io.github.kangwooju.doclens.mcp.search.facade.SearchFacade;
import io.github.kangwooju.doclens.mcp.search.repository.ChunkSearchRepository;
import io.github.kangwooju.doclens.mcp.search.repository.SectionTreeRepository;
import io.github.kangwooju.doclens.mcp.search.service.QueryEmbeddingService;
import io.github.kangwooju.doclens.mcp.search.service.SearchService;
import io.github.kangwooju.doclens.mcp.search.store.PackVectorStore;
import io.github.kangwooju.doclens.mcp.search.type.SearchMode;

/**
 * 시험 캐시 루트 위에 실제 객체로 조립한 검색 계층
 */
public record SearchFixtures(
        InstalledPackService installedPackService,
        SearchService searchService,
        SearchFacade searchFacade,
        QueryEmbeddingService queryEmbeddingService
) implements AutoCloseable {

    /** cacheRoot를 훑어 스냅숏을 공개한 BM25 검색 계층 */
    public static SearchFixtures over(Path cacheRoot) {

        return over(
                cacheRoot,
                properties(
                        cacheRoot,
                        SearchMode.BM25,
                        cacheRoot
                                .resolve("models")
                )
        );
    }

    /** cacheRoot를 훑어 검색 모델 적재 뒤 스냅숏을 공개한 검색 계층 */
    public static SearchFixtures over(
            Path cacheRoot,
            SearchProperties properties
    ) {

        SearchFixtures fixtures = unpublished(
                cacheRoot,
                properties
        );
        InstalledPackService installedPackService = fixtures
                .installedPackService();
        PackSnapshot snapshot = installedPackService
                .scan();

        fixtures
                .queryEmbeddingService()
                .prepare(snapshot);
        installedPackService
                .publish(snapshot);

        return fixtures;
    }

    /** 작은 시험 모델 계약을 쓰는 검색 설정 */
    public static SearchProperties properties(
            Path cacheRoot,
            SearchMode mode,
            Path modelDir
    ) {

        return new SearchProperties(
                mode,
                null,
                TinyE5Fixture
                        .contract(),
                modelDir,
                cacheRoot
        );
    }

    /** 스냅숏 공개 전 BM25 검색 계층 */
    public static SearchFixtures unpublished(Path cacheRoot) {

        return unpublished(
                cacheRoot,
                properties(
                        cacheRoot,
                        SearchMode.BM25,
                        cacheRoot
                                .resolve("models")
                )
        );
    }

    /** 스냅숏 공개 전 검색 계층 */
    public static SearchFixtures unpublished(
            Path cacheRoot,
            SearchProperties properties
    ) {

        InstalledPackService installedPackService = new InstalledPackService(
                new InstalledPackStore(
                        new CacheDirectory(cacheRoot),
                        PackInstalls.DEV
                ),
                new VersionOrderPolicy()
        ) {

            /** 공개 전 조회를 기다리지 않음 */
            @Override
            protected Duration readyWait() {

                return Duration.ZERO;
            }
        };
        PackVectorStore packVectorStore = new PackVectorStore(properties);
        QueryEmbeddingService queryEmbeddingService = new QueryEmbeddingService(
                properties,
                packVectorStore
        );
        SearchService searchService = new SearchService(
                new ChunkSearchRepository(
                        new HeadingPathConverter(),
                        new SearchTermsConverter(),
                        new SourceMapConverter()
                ),
                new SectionTreeRepository(
                        new HeadingPathConverter(),
                        new SourceMapConverter()
                ),
                packVectorStore
        );

        return new SearchFixtures(
                installedPackService,
                searchService,
                new SearchFacade(
                        installedPackService,
                        searchService,
                        queryEmbeddingService
                ),
                queryEmbeddingService
        );
    }

    /** 검색 모델과 공개한 스냅숏의 Reader 닫기 */
    @Override
    public void close() {

        queryEmbeddingService
                .close();
        installedPackService
                .close();
    }
}
