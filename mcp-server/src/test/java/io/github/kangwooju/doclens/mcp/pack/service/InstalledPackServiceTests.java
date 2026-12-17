package io.github.kangwooju.doclens.mcp.pack.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import io.github.kangwooju.doclens.core.pack.fixture.TestPacks;
import io.github.kangwooju.doclens.mcp.global.cache.CacheDirectory;
import io.github.kangwooju.doclens.mcp.global.response.exception.ToolFailureException;
import io.github.kangwooju.doclens.mcp.global.response.type.Readiness;
import io.github.kangwooju.doclens.mcp.global.response.type.ToolErrorCode;
import io.github.kangwooju.doclens.mcp.pack.PackInstalls;
import io.github.kangwooju.doclens.mcp.pack.policy.VersionOrderPolicy;
import io.github.kangwooju.doclens.mcp.pack.store.InstalledPackStore;
import io.github.kangwooju.doclens.mcp.pack.store.InstalledPackStore.PackSnapshot;

@DisplayName("설치 Pack 서비스의 스냅숏 공개")
class InstalledPackServiceTests {

    @TempDir
    Path cacheRoot;

    @Test
    @DisplayName("공개 전 STARTING 준비 상태, 이전 갱신 상태 없음, 조회의 NOT_READY 오류")
    void notReadyBeforePublish() {

        PackInstalls
                .install(
                        cacheRoot,
                        TestPacks
                                .builder()
                                .document("overview")
                                .chunk("Spring Boot overview")
                );

        try (InstalledPackService service = service()) {
            assertFalse(service
                    .published());
            assertEquals(
                    Readiness.STARTING,
                    service
                            .readiness()
            );
            assertNull(service
                    .updateStatus());
            assertEquals(
                    ToolErrorCode.NOT_READY,
                    assertThrows(
                            ToolFailureException.class,
                            service::installed
                    )
                            .code()
            );

            service
                    .publish(service
                            .scan());

            assertTrue(service
                    .published());
            assertEquals(
                    Readiness.READY_STALE,
                    service
                            .readiness()
            );
            assertEquals(
                    1,
                    service
                            .installed()
                            .size()
            );
        }
    }

    @Test
    @DisplayName("두 번째 스냅숏 공개 거절")
    void publishesOnce() {

        try (InstalledPackService service = service()) {
            service
                    .publish(service
                            .scan());

            try (PackSnapshot second = service
                    .scan()) {
                assertThrows(
                        IllegalStateException.class,
                        () -> service
                                .publish(second)
                );
            }
        }
    }

    @Test
    @DisplayName("닫은 뒤 공개 거절과 받은 스냅숏 닫기, 준비 상태는 STARTING이 아닌 NOT_READY")
    void refusesPublishAfterClose() throws SQLException {

        PackInstalls
                .install(
                        cacheRoot,
                        TestPacks
                                .builder()
                                .document("overview")
                                .chunk("Spring Boot overview")
                );

        InstalledPackService service = service();

        service
                .publish(service
                        .scan());
        service
                .close();

        PackSnapshot late = service
                .scan();

        assertThrows(
                IllegalStateException.class,
                () -> service
                        .publish(late)
        );
        assertTrue(late
                .read(
                        late
                                .installed()
                                .getFirst(),
                        Connection::isClosed
                ));
        assertEquals(
                Readiness.NOT_READY,
                service
                        .readiness()
        );
    }

    // 시험 캐시 루트 기준 서비스
    private InstalledPackService service() {

        return new InstalledPackService(
                new InstalledPackStore(
                        new CacheDirectory(cacheRoot),
                        PackInstalls.DEV
                ),
                new VersionOrderPolicy()
        );
    }
}
