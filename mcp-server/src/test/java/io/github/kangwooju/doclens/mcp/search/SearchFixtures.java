package io.github.kangwooju.doclens.mcp.search;

import java.nio.file.Path;

import io.github.kangwooju.doclens.mcp.global.cache.CacheDirectory;
import io.github.kangwooju.doclens.mcp.pack.policy.VersionOrderPolicy;
import io.github.kangwooju.doclens.mcp.pack.service.InstalledPackService;
import io.github.kangwooju.doclens.mcp.pack.store.InstalledPackStore;
import io.github.kangwooju.doclens.mcp.search.converter.HeadingPathConverter;
import io.github.kangwooju.doclens.mcp.search.converter.SearchTermsConverter;
import io.github.kangwooju.doclens.mcp.search.converter.SourceMapConverter;
import io.github.kangwooju.doclens.mcp.search.facade.SearchFacade;
import io.github.kangwooju.doclens.mcp.search.repository.ChunkSearchRepository;
import io.github.kangwooju.doclens.mcp.search.repository.SectionTreeRepository;
import io.github.kangwooju.doclens.mcp.search.service.SearchService;

/**
 * 시험 캐시 루트 위에 실제 객체로 조립한 검색 계층
 */
public record SearchFixtures(
        InstalledPackService installedPackService,
        SearchService searchService,
        SearchFacade searchFacade
) implements AutoCloseable {

    /** cacheRoot를 훑어 스냅숏을 공개한 검색 계층 */
    public static SearchFixtures over(Path cacheRoot) {

        SearchFixtures fixtures = unpublished(cacheRoot);
        InstalledPackService installedPackService = fixtures
                .installedPackService();

        installedPackService
                .publish(installedPackService
                        .scan());

        return fixtures;
    }

    /** 스냅숏 공개 전 검색 계층 */
    public static SearchFixtures unpublished(Path cacheRoot) {

        InstalledPackService installedPackService = new InstalledPackService(
                new InstalledPackStore(new CacheDirectory(cacheRoot)),
                new VersionOrderPolicy()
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
                )
        );

        return new SearchFixtures(
                installedPackService,
                searchService,
                new SearchFacade(
                        installedPackService,
                        searchService
                )
        );
    }

    /** 공개한 스냅숏의 Reader 닫기 */
    @Override
    public void close() {

        installedPackService
                .close();
    }
}
