package io.github.kangwooju.doclens.mcp.update;

import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/**
 * 자식 JVM에서 install.lock을 쥐는 시험용 다른 서버 프로세스 대역
 * 인자: 잠금 파일, 쥐는 시간(밀리초), 선택으로 옮길 원본과 대상 디렉터리
 * 잠금을 잡으면 stdout에 LOCKED, 쥐는 동안 원본을 대상으로 옮긴 뒤 잠금을 풀고 종료
 */
public final class LockHolder {

    // main 전용
    private LockHolder() {
    }

    /** 잠금 잡기, 대기, 설치 흉내, 풀기 */
    public static void main(String[] args) throws Exception {

        try (FileChannel channel = FileChannel
                .open(
                        Path
                                .of(args[0]),
                        StandardOpenOption.CREATE,
                        StandardOpenOption.WRITE
                );
                FileLock lock = channel
                        .lock()) {
            System.out
                    .println("LOCKED");
            System.out
                    .flush();
            Thread
                    .sleep(Long
                            .parseLong(args[1]));

            if (args.length == 4) {
                Path target = Path
                        .of(args[3]);
                Files
                        .createDirectories(target
                                .getParent());
                Files
                        .move(
                                Path
                                        .of(args[2]),
                                target
                        );
            }
        }
    }
}
