package io.github.kangwooju.doclens.mcp.update.handler;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.time.Duration;

import io.github.kangwooju.doclens.mcp.update.dto.S3Reply;
import io.github.kangwooju.doclens.mcp.update.exception.PackUpdateException;
import io.github.kangwooju.doclens.mcp.update.type.UpdateFailure;

/**
 * object key 하나의 GET을 응답 코드로 바꾸는 Pack 원본 Handler, S3 버킷과 공개 채널 중 설정된 하나
 * 없는 key는 404 NoSuchKey로 돌려줘 ManifestPolicy의 없음 판정을 그대로 씀
 */
public interface PackSourceHandler extends AutoCloseable {

    /** 호출 하나의 상한, 남은 전체 시간이 더 짧으면 그 시간 */
    Duration CALL_TIMEOUT = Duration
            .ofSeconds(20);

    /** 응답이 멈춘 소켓을 끊는 시간 */
    Duration SOCKET_TIMEOUT = Duration
            .ofSeconds(10);

    /** 본문 복사 버퍼 크기 */
    int BUFFER_BYTES = 64 * 1024;

    /**
     * key 본문을 sink에 쓰기, 성공이면 200, 오류 응답이면 그 상태 코드와 오류 코드
     * 매 read마다 전체 상한과 취소를 확인하고, maxBytes를 넘거나 상한에 닿으면 연결을 끊고 실패
     */
    S3Reply get(
            String key,
            OutputStream sink,
            long maxBytes,
            long deadlineNanos
    );

    /** 연결 자원 닫기 */
    @Override
    void close();

    /** 본문 복사, maxBytes까지만 쓰고 maxBytes + 1에 닿거나 상한, 취소면 abort 뒤 실패 */
    static void copy(
            InputStream body,
            Runnable abort,
            OutputStream sink,
            long maxBytes,
            long deadlineNanos,
            String key
    ) throws IOException {

        byte[] buffer = new byte[BUFFER_BYTES];
        long total = 0;
        int read;

        while ((read = body
                .read(
                        buffer,
                        0,
                        (int) Math
                                .min(
                                        buffer.length,
                                        maxBytes + 1 - total
                                )
                )) != -1) {
            total += read;

            if (System
                    .nanoTime() - deadlineNanos >= 0 || Thread
                            .currentThread()
                            .isInterrupted()) {
                abort
                        .run();

                throw new PackUpdateException(
                        UpdateFailure.TIMEOUT,
                        "update deadline reached while reading " + key
                );
            }

            try {
                sink
                        .write(
                                buffer,
                                0,
                                (int) (read - Math
                                        .max(
                                                0,
                                                total - maxBytes
                                        ))
                        );
            } catch (IOException exception) {
                abort
                        .run();

                throw new PackUpdateException(
                        UpdateFailure.WRITE_FAILED,
                        "cannot write " + key + " locally",
                        exception
                );
            }

            if (total > maxBytes) {
                abort
                        .run();

                throw new PackUpdateException(
                        UpdateFailure.TOO_LARGE,
                        key + " is longer than " + maxBytes + " bytes"
                );
            }
        }
    }

    /** min(호출 상한, 남은 전체 시간), 남은 시간이 없거나 스레드가 취소됐으면 TIMEOUT */
    static Duration callTimeout(long deadlineNanos) {

        if (Thread
                .currentThread()
                .isInterrupted()) {
            throw new PackUpdateException(
                    UpdateFailure.TIMEOUT,
                    "pack update cancelled"
            );
        }

        long remaining = deadlineNanos - System
                .nanoTime();

        if (remaining <= 0) {
            throw new PackUpdateException(
                    UpdateFailure.TIMEOUT,
                    "update deadline reached"
            );
        }

        Duration left = Duration
                .ofNanos(remaining);

        return left
                .compareTo(CALL_TIMEOUT) < 0
                ? left
                : CALL_TIMEOUT;
    }
}
