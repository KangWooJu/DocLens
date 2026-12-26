package io.github.kangwooju.doclens.mcp.pack.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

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

    // 시험이 끝날 때까지 스스로 풀리지 않는 대기 상한
    private static final Duration LONG_WAIT = Duration
            .ofMinutes(5);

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

        try (InstalledPackService service = service(Duration.ZERO)) {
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

    @Test
    @DisplayName("공개 전에 시작한 조회가 공개를 기다렸다가 설치 Pack 목록 반환")
    void waitsForPublish() throws Exception {

        PackInstalls
                .install(
                        cacheRoot,
                        TestPacks
                                .builder()
                                .document("overview")
                                .chunk("Spring Boot overview")
                );

        try (InstalledPackService service = service(LONG_WAIT)) {
            CompletableFuture<Integer> early = CompletableFuture
                    .supplyAsync(() -> service
                            .installed()
                            .size());

            assertThrows(
                    TimeoutException.class,
                    () -> early
                            .get(
                                    200,
                                    TimeUnit.MILLISECONDS
                            )
            );

            service
                    .publish(service
                            .scan());

            assertEquals(
                    1,
                    early
                            .get(
                                    5,
                                    TimeUnit.SECONDS
                            )
            );
        }
    }

    @Test
    @DisplayName("공개 없이 준비가 끝나거나 닫히면 기다리던 조회를 바로 끝냄")
    void releasesWaitersWithoutPublish() throws Exception {

        InstalledPackService abandoned = service(LONG_WAIT);
        CompletableFuture<PackSnapshot> first = CompletableFuture
                .supplyAsync(abandoned::snapshot);

        assertThrows(
                TimeoutException.class,
                () -> first
                        .get(
                                200,
                                TimeUnit.MILLISECONDS
                        )
        );

        abandoned
                .abandon();

        ExecutionException failure = assertThrows(
                ExecutionException.class,
                () -> first
                        .get(
                                5,
                                TimeUnit.SECONDS
                        )
        );
        assertEquals(
                ToolErrorCode.NOT_READY,
                ((ToolFailureException) failure
                        .getCause())
                        .code()
        );
        assertEquals(
                Readiness.NOT_READY,
                abandoned
                        .readiness()
        );

        InstalledPackService closed = service(LONG_WAIT);
        CompletableFuture<Integer> second = CompletableFuture
                .supplyAsync(() -> closed
                        .installed()
                        .size());

        assertThrows(
                TimeoutException.class,
                () -> second
                        .get(
                                200,
                                TimeUnit.MILLISECONDS
                        )
        );

        closed
                .close();

        assertEquals(
                0,
                second
                        .get(
                                5,
                                TimeUnit.SECONDS
                        )
        );
    }

    // 기본 대기 상한의 서비스
    private InstalledPackService service() {

        return service(InstalledPackService.DEFAULT_READY_WAIT);
    }

    // 시험 캐시 루트와 대기 상한 기준 서비스
    private InstalledPackService service(Duration readyWait) {

        return new InstalledPackService(
                new InstalledPackStore(
                        new CacheDirectory(cacheRoot),
                        PackInstalls.DEV
                ),
                new VersionOrderPolicy()
        ) {

            /** 시험에서 정한 대기 상한 */
            @Override
            protected Duration readyWait() {

                return readyWait;
            }
        };
    }
}
