package io.github.kangwooju.doclens.mcp.update;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import io.github.kangwooju.doclens.mcp.update.facade.PackUpdateFacade;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 애플리케이션 준비 뒤 Pack 갱신 실행 진입부
 * STDIO 연결을 막지 않도록 별도 스레드 하나에서 실행
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class PackUpdateStarter implements AutoCloseable {

    private static final long SHUTDOWN_WAIT_SECONDS = 10;

    private final PackUpdateFacade packUpdateFacade;

    private final ExecutorService executor = Executors
            .newSingleThreadExecutor(Thread
                    .ofPlatform()
                    .name("doclens-pack-update")
                    .daemon(true)
                    .factory());

    /** 준비 이벤트에서 갱신 스레드 시작 */
    @EventListener(ApplicationReadyEvent.class)
    public void start() {

        executor
                .execute(() -> {
                    try {
                        packUpdateFacade
                                .update();
                    } catch (RuntimeException exception) {
                        log
                                .error(
                                        "pack update failed",
                                        exception
                                );
                    }
                });
    }

    /** 갱신 스레드 취소와 합류 */
    @Override
    public void close() throws InterruptedException {

        executor
                .shutdownNow();

        if (!executor
                .awaitTermination(
                        SHUTDOWN_WAIT_SECONDS,
                        TimeUnit.SECONDS
                )) {
            log
                    .warn("pack update did not stop in time");
        }
    }
}
