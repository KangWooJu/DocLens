package io.github.kangwooju.doclens.mcp.update.facade;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import io.github.kangwooju.doclens.core.pack.fixture.TestPacks;
import io.github.kangwooju.doclens.mcp.global.cache.CacheDirectory;
import io.github.kangwooju.doclens.mcp.global.response.type.Readiness;
import io.github.kangwooju.doclens.mcp.pack.PackInstalls;
import io.github.kangwooju.doclens.mcp.pack.policy.VersionOrderPolicy;
import io.github.kangwooju.doclens.mcp.pack.service.InstalledPackService;
import io.github.kangwooju.doclens.mcp.pack.store.InstalledPackStore;
import io.github.kangwooju.doclens.mcp.pack.store.InstalledPackStore.PackSnapshot;

@DisplayName("Pack 갱신 Facade")
class PackUpdateFacadeTests {

    @TempDir
    Path cacheRoot;

    @Test
    @DisplayName("로컬 훑기 뒤 스냅숏 한 번 공개")
    void scansAndPublishes() {

        PackInstalls
                .install(
                        cacheRoot,
                        TestPacks
                                .builder()
                                .document("overview")
                                .chunk("Spring Boot overview")
                );

        try (InstalledPackService service = new InstalledPackService(
                new InstalledPackStore(new CacheDirectory(cacheRoot)),
                new VersionOrderPolicy()
        )) {
            assertFalse(service
                    .published());

            new PackUpdateFacade(service)
                    .update();

            assertTrue(service
                    .published());
            assertEquals(
                    1,
                    service
                            .installed()
                            .size()
            );
        }
    }

    @Test
    @DisplayName("훑기 실패 시 빈 스냅숏 공개와 NOT_READY")
    void publishesEmptySnapshotWhenScanFails() {

        InstalledPackStore failing = new InstalledPackStore(new CacheDirectory(cacheRoot)) {

            /** 늘 실패하는 훑기 대역 */
            @Override
            public PackSnapshot scan() {

                throw new IllegalStateException("scan failed");
            }
        };

        try (InstalledPackService service = new InstalledPackService(
                failing,
                new VersionOrderPolicy()
        )) {
            new PackUpdateFacade(service)
                    .update();

            assertTrue(service
                    .published());
            assertEquals(
                    Readiness.NOT_READY,
                    service
                            .readiness()
            );
            assertTrue(service
                    .installed()
                    .isEmpty());
        }
    }
}
