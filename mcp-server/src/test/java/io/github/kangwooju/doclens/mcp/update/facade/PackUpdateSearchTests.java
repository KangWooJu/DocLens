package io.github.kangwooju.doclens.mcp.update.facade;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import io.github.kangwooju.doclens.core.pack.fixture.TestPacks;
import io.github.kangwooju.doclens.embedding.onnx.OnnxTextEmbedder;
import io.github.kangwooju.doclens.embedding.onnx.fixture.TinyE5Fixture;
import io.github.kangwooju.doclens.mcp.global.cache.CacheDirectory;
import io.github.kangwooju.doclens.mcp.global.mcp.dto.ServerIdentity;
import io.github.kangwooju.doclens.mcp.global.response.type.Readiness;
import io.github.kangwooju.doclens.mcp.pack.PackInstalls;
import io.github.kangwooju.doclens.mcp.pack.dto.PackUpdateState;
import io.github.kangwooju.doclens.mcp.pack.policy.VersionOrderPolicy;
import io.github.kangwooju.doclens.mcp.pack.service.InstalledPackService;
import io.github.kangwooju.doclens.mcp.pack.store.InstalledPackStore;
import io.github.kangwooju.doclens.mcp.pack.store.InstalledPackStore.PackSnapshot;
import io.github.kangwooju.doclens.mcp.search.SearchFixtures;
import io.github.kangwooju.doclens.mcp.search.dto.SearchProperties;
import io.github.kangwooju.doclens.mcp.search.dto.SearchStatus;
import io.github.kangwooju.doclens.mcp.search.service.QueryEmbeddingService;
import io.github.kangwooju.doclens.mcp.search.store.PackVectorStore;
import io.github.kangwooju.doclens.mcp.search.type.SearchMode;
import io.github.kangwooju.doclens.mcp.status.dto.StatusAttributes;
import io.github.kangwooju.doclens.mcp.status.facade.StatusFacade;
import io.github.kangwooju.doclens.mcp.update.UpdateRig;
import io.github.kangwooju.doclens.mcp.update.dto.UpdateProperties;
import tools.jackson.databind.json.JsonMapper;

@DisplayName("갱신 뒤 공개 전 검색 모델 적재")
class PackUpdateSearchTests {

    private static final ServerIdentity IDENTITY = new ServerIdentity(
            "doclens",
            "test",
            "2025-06-18"
    );

    @TempDir
    Path cacheRoot;

    @Test
    @DisplayName("갱신 꺼짐 경로: 공개 순간 이미 hybrid, get_status search와 VECTOR capability")
    void preparesSearchBeforePublishing() {

        Path modelDir = TinyE5Fixture
                .install(cacheRoot
                        .resolve("model-files"));

        try (OnnxTextEmbedder embedder = OnnxTextEmbedder
                .open(
                        TinyE5Fixture
                                .contract(),
                        modelDir,
                        cacheRoot,
                        1
                )) {
            PackInstalls
                    .install(
                            cacheRoot,
                            TestPacks
                                    .builder()
                                    .document("overview")
                                    .chunk("Spring Boot overview")
                                    .embedder(embedder)
                    );
        }

        SearchProperties properties = SearchFixtures
                .properties(
                        cacheRoot,
                        SearchMode.HYBRID,
                        modelDir
                );
        QueryEmbeddingService queryEmbeddingService = new QueryEmbeddingService(
                properties,
                new PackVectorStore(properties)
        );
        AtomicReference<SearchStatus> atPublish = new AtomicReference<>();
        InstalledPackService service = new InstalledPackService(
                new InstalledPackStore(
                        new CacheDirectory(cacheRoot),
                        PackInstalls.DEV
                ),
                new VersionOrderPolicy()
        ) {

            /** 공개 순간의 검색 상태 기록 */
            @Override
            public synchronized void publish(
                    PackSnapshot snapshot,
                    Map<String, PackUpdateState> results
            ) {

                atPublish
                        .set(queryEmbeddingService
                                .status());
                super
                        .publish(
                                snapshot,
                                results
                        );
            }
        };

        try (queryEmbeddingService;
                UpdateRig rig = new UpdateRig(
                        cacheRoot,
                        disabled(),
                        null,
                        service,
                        queryEmbeddingService
                )) {
            rig
                    .update();

            assertEquals(
                    "hybrid",
                    atPublish
                            .get()
                            .packs()
                            .getFirst()
                            .modeEffective()
            );

            StatusAttributes status = new StatusFacade(
                    IDENTITY,
                    service,
                    queryEmbeddingService
            )
                    .status()
                    .attributes();

            assertEquals(
                    Readiness.READY_STALE,
                    status
                            .readiness()
            );
            assertEquals(
                    List
                            .of(
                                    "BM25",
                                    "VECTOR"
                            ),
                    status
                            .capabilities()
            );
            assertEquals(
                    "hybrid",
                    status
                            .search()
                            .modeRequested()
            );
            assertEquals(
                    TinyE5Fixture
                            .contract()
                            .modelKey(),
                    status
                            .search()
                            .packs()
                            .getFirst()
                            .modelKey()
            );
        }
    }

    @Test
    @DisplayName("bm25 모드 get_status: search 칸 없음, capabilities BM25만")
    void bm25StatusKeepsShape() {

        PackInstalls
                .install(
                        cacheRoot,
                        TestPacks
                                .builder()
                                .document("overview")
                                .chunk("Spring Boot overview")
                );

        try (SearchFixtures search = SearchFixtures
                .over(cacheRoot)) {
            StatusAttributes status = new StatusFacade(
                    IDENTITY,
                    search
                            .installedPackService(),
                    search
                            .queryEmbeddingService()
            )
                    .status()
                    .attributes();

            assertNull(status
                    .search());
            assertEquals(
                    List
                            .of("BM25"),
                    status
                            .capabilities()
            );
            assertFalse(JsonMapper
                    .builder()
                    .build()
                    .valueToTree(status)
                    .has("search"));
            assertTrue(JsonMapper
                    .builder()
                    .build()
                    .valueToTree(status)
                    .has("errorCode"));
        }
    }

    // 버킷 없는(갱신 꺼짐) 설정
    private static UpdateProperties disabled() {

        return new UpdateProperties(
                new UpdateProperties.S3(
                        null,
                        null,
                        null,
                        null
                ),
                null,
                new UpdateProperties.Update(Duration
                        .ofSeconds(30)),
                List
                        .of()
        );
    }
}
