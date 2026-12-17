package io.github.kangwooju.doclens.mcp.update;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

import io.github.kangwooju.doclens.mcp.global.cache.CacheDirectory;
import io.github.kangwooju.doclens.mcp.pack.PackInstalls;
import io.github.kangwooju.doclens.mcp.pack.policy.VersionOrderPolicy;
import io.github.kangwooju.doclens.mcp.pack.service.InstalledPackService;
import io.github.kangwooju.doclens.mcp.pack.store.InstalledPackStore;
import io.github.kangwooju.doclens.mcp.search.SearchFixtures;
import io.github.kangwooju.doclens.mcp.search.service.QueryEmbeddingService;
import io.github.kangwooju.doclens.mcp.search.store.PackVectorStore;
import io.github.kangwooju.doclens.mcp.search.type.SearchMode;
import io.github.kangwooju.doclens.mcp.update.dto.UpdateProperties;
import io.github.kangwooju.doclens.mcp.update.facade.PackUpdateFacade;
import io.github.kangwooju.doclens.mcp.update.handler.PackSourceHandler;
import io.github.kangwooju.doclens.mcp.update.handler.S3ManifestHandler;
import io.github.kangwooju.doclens.mcp.update.policy.ManifestPolicy;
import io.github.kangwooju.doclens.mcp.update.service.PackInstallService;
import io.github.kangwooju.doclens.mcp.update.service.PackProbeService;
import io.github.kangwooju.doclens.mcp.update.store.PackInstallStore;
import io.github.kangwooju.doclens.mcp.update.store.UpdateStateStore;

/** 시험 캐시와 설정 위에 실제 객체로 조립한 갱신 계층 */
public final class UpdateRig implements AutoCloseable {

    private final InstalledPackService installedPackService;

    private final PackSourceHandler packSourceHandler;

    private final PackUpdateFacade packUpdateFacade;

    /** 캐시 루트와 설정, 저장소 대역(null이면 실제), 검색 쪽과 함께 쓰는 Pack 서비스(null이면 새로), BM25 검색 */
    public UpdateRig(
            Path cacheRoot,
            UpdateProperties properties,
            PackInstallStore packInstallStore,
            InstalledPackService installedPackService
    ) {

        this(
                cacheRoot,
                properties,
                packInstallStore,
                installedPackService,
                bm25(cacheRoot)
        );
    }

    /** 캐시 루트와 설정, 저장소 대역(null이면 실제), Pack 서비스(null이면 새로), 공개 전 적재할 검색 서비스 */
    public UpdateRig(
            Path cacheRoot,
            UpdateProperties properties,
            PackInstallStore packInstallStore,
            InstalledPackService installedPackService,
            QueryEmbeddingService queryEmbeddingService
    ) {

        this(
                cacheRoot,
                properties,
                new S3ManifestHandler(properties),
                packInstallStore,
                installedPackService,
                queryEmbeddingService
        );
    }

    /** 캐시 루트와 설정, Pack 원본 Handler만 지정하고 나머지는 실제 객체, BM25 검색 */
    public UpdateRig(
            Path cacheRoot,
            UpdateProperties properties,
            PackSourceHandler packSourceHandler
    ) {

        this(
                cacheRoot,
                properties,
                packSourceHandler,
                null,
                null,
                bm25(cacheRoot)
        );
    }

    // 설정의 채널 URL로 캐시 하위 디렉터리를 정하는 조립
    private UpdateRig(
            Path cacheRoot,
            UpdateProperties properties,
            PackSourceHandler packSourceHandler,
            PackInstallStore packInstallStore,
            InstalledPackService installedPackService,
            QueryEmbeddingService queryEmbeddingService
    ) {

        CacheDirectory cacheDirectory = new CacheDirectory(cacheRoot)
                .forChannel(properties
                        .channelUrl());
        ManifestPolicy manifestPolicy = new ManifestPolicy();
        PackInstallStore store = packInstallStore != null
                ? packInstallStore
                : new PackInstallStore(cacheDirectory);
        // 설치 경로의 검증 기록까지 실제로 쓰는 출시 버전
        InstalledPackStore installedPackStore = new InstalledPackStore(
                cacheDirectory,
                PackInstalls.RELEASE
        );

        this.installedPackService = installedPackService != null
                ? installedPackService
                : new InstalledPackService(
                        installedPackStore,
                        new VersionOrderPolicy()
                );
        this.packSourceHandler = packSourceHandler;
        this.packUpdateFacade = new PackUpdateFacade(
                this.installedPackService,
                new PackProbeService(
                        packSourceHandler,
                        manifestPolicy
                ),
                new PackInstallService(
                        packSourceHandler,
                        manifestPolicy,
                        store,
                        new UpdateStateStore(
                                cacheDirectory,
                                store
                        ),
                        installedPackStore
                ),
                properties,
                queryEmbeddingService
        );
    }

    /** 실제 객체만 쓴 갱신 계층 */
    public UpdateRig(
            Path cacheRoot,
            UpdateProperties properties
    ) {

        this(
                cacheRoot,
                properties,
                null,
                null
        );
    }

    /** 가짜 S3를 가리키는 설정, packs가 비면 설치된 packId 대상 */
    public static UpdateProperties properties(
            FakeS3 s3,
            Duration timeout,
            String... packs
    ) {

        return new UpdateProperties(
                new UpdateProperties.S3(
                        FakeS3.BUCKET,
                        "us-east-1",
                        FakeS3.PROFILE,
                        s3
                                .endpoint()
                ),
                null,
                new UpdateProperties.Update(timeout),
                List
                        .of(packs)
        );
    }

    // 캐시 루트 기준 BM25 검색 서비스
    private static QueryEmbeddingService bm25(Path cacheRoot) {

        return new QueryEmbeddingService(
                SearchFixtures
                        .properties(
                                cacheRoot,
                                SearchMode.BM25,
                                cacheRoot
                                        .resolve("models")
                        ),
                new PackVectorStore(SearchFixtures
                        .properties(
                                cacheRoot,
                                SearchMode.BM25,
                                cacheRoot
                                        .resolve("models")
                        ))
        );
    }

    /** 갱신 한 번 */
    public void update() {

        packUpdateFacade
                .update();
    }

    /** 갱신 결과를 공개한 Pack 서비스 */
    public InstalledPackService service() {

        return installedPackService;
    }

    /** Pack 서비스와 Pack 원본 Handler 닫기 */
    @Override
    public void close() {

        installedPackService
                .close();
        packSourceHandler
                .close();
    }
}
