package io.github.kangwooju.doclens.mcp.status.facade;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import io.github.kangwooju.doclens.core.pack.fixture.TestPacks;
import io.github.kangwooju.doclens.mcp.global.cache.CacheDirectory;
import io.github.kangwooju.doclens.mcp.global.mcp.dto.ServerIdentity;
import io.github.kangwooju.doclens.mcp.global.response.type.Readiness;
import io.github.kangwooju.doclens.mcp.pack.PackInstalls;
import io.github.kangwooju.doclens.mcp.pack.policy.VersionOrderPolicy;
import io.github.kangwooju.doclens.mcp.pack.service.InstalledPackService;
import io.github.kangwooju.doclens.mcp.pack.store.InstalledPackStore;
import io.github.kangwooju.doclens.mcp.search.SearchFixtures;
import io.github.kangwooju.doclens.mcp.status.dto.StatusAttributes;

@DisplayName("서버 상태 Facade")
class StatusFacadeTests {

    @TempDir
    Path cacheRoot;

    @Test
    @DisplayName("공개 전 진행 상태와 빈 Build 목록, 공개 뒤 installedBuilds의 publicationSequence, 닫은 뒤 NOT_READY")
    void reportsProgressThenPublication() {

        PackInstalls
                .publish(
                        PackInstalls
                                .install(
                                        cacheRoot,
                                        TestPacks
                                                .builder()
                                                .document("overview")
                                                .chunk("Spring Boot overview")
                                ),
                        3
                );

        try (InstalledPackService service = new InstalledPackService(
                new InstalledPackStore(
                        new CacheDirectory(cacheRoot),
                        PackInstalls.DEV
                ),
                new VersionOrderPolicy()
        )) {
            StatusFacade facade = new StatusFacade(
                    new ServerIdentity(
                            "doclens",
                            "test",
                            "2025-06-18"
                    ),
                    service,
                    SearchFixtures
                            .unpublished(cacheRoot)
                            .queryEmbeddingService()
            );
            StatusAttributes before = facade
                    .status()
                    .attributes();

            assertEquals(
                    Readiness.STARTING,
                    before
                            .readiness()
            );
            assertNull(before
                    .updateStatus());
            assertTrue(before
                    .installedBuilds()
                    .isEmpty());

            service
                    .publish(service
                            .scan());

            assertEquals(
                    3L,
                    facade
                            .status()
                            .attributes()
                            .installedBuilds()
                            .getFirst()
                            .publicationSequence()
            );

            service
                    .close();

            StatusAttributes closed = facade
                    .status()
                    .attributes();

            assertEquals(
                    Readiness.NOT_READY,
                    closed
                            .readiness()
            );
            assertTrue(closed
                    .installedBuilds()
                    .isEmpty());
        }
    }
}
