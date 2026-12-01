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
import io.github.kangwooju.doclens.mcp.pack.PackInstalls;
import io.github.kangwooju.doclens.mcp.pack.policy.VersionOrderPolicy;
import io.github.kangwooju.doclens.mcp.pack.service.InstalledPackService;
import io.github.kangwooju.doclens.mcp.pack.store.InstalledPackStore;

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
}
