package io.github.kangwooju.doclens.maintenance;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class MaintenanceApplication {

    // 시작 실패 종료 코드, 명세의 실패와 같음
    private static final int FAILURE = 3;

    /** 명령 하나 실행 뒤 그 종료 코드로 끝냄 */
    public static void main(String[] args) {

        int exitCode;

        try {
            exitCode = SpringApplication
                    .exit(SpringApplication
                            .run(
                                    MaintenanceApplication.class,
                                    args
                            ));
        } catch (RuntimeException exception) {
            exitCode = FAILURE;
        }

        System
                .exit(exitCode);
    }
}
