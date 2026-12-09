package io.github.kangwooju.doclens.mcp;

import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.OutputStream;

import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.ConfigurableApplicationContext;

import io.github.kangwooju.doclens.mcp.global.cache.CacheDirectory;
import io.github.kangwooju.doclens.mcp.global.mcp.EndOfInputSignal;
import io.github.kangwooju.doclens.mcp.global.mcp.dto.ProtocolStreams;
import io.github.kangwooju.doclens.mcp.update.dto.UpdateProperties;

/**
 * 로컬 STDIO MCP 서버 진입점
 * stdout은 JSON-RPC 전용, stdin이 닫히면 프로세스 종료
 * 설정 파일은 jar 안 classpath만 읽음(에이전트가 띄우는 작업 디렉터리의 application.*, config/는 읽지 않음)
 */
@SpringBootApplication
public class McpServerApplication {

    /** 로그 디렉터리 시스템 속성 이름(logback-spring.xml에서 사용) */
    public static final String LOG_DIR_PROPERTY = "doclens.log.dir";

    private static final String CONFIG_LOCATION_PROPERTY = "spring.config.location";

    private static final String CONFIG_LOCATION = "optional:classpath:/";

    /** stdout을 프로토콜 전용으로 분리한 뒤 서버 실행 */
    public static void main(String[] args) {

        OutputStream protocolOutput = new FileOutputStream(FileDescriptor.out);
        System
                .setOut(System.err);

        CacheDirectory cacheDirectory = cacheDirectoryOrExit();

        if (System
                .getProperty(LOG_DIR_PROPERTY) == null) {
            System
                    .setProperty(
                            LOG_DIR_PROPERTY,
                            cacheDirectory
                                    .logs()
                                    .toString()
                    );
        }

        System
                .setProperty(
                        CONFIG_LOCATION_PROPERTY,
                        CONFIG_LOCATION
                );

        EndOfInputSignal input = new EndOfInputSignal(System.in);
        SpringApplication application = new SpringApplication(McpServerApplication.class);
        application
                .addInitializers(context -> {
                    ConfigurableListableBeanFactory beans = context
                            .getBeanFactory();
                    beans
                            .registerSingleton(
                                    "protocolStreams",
                                    new ProtocolStreams(
                                            input,
                                            protocolOutput,
                                            input::signalEnd
                                    )
                            );
                    beans
                            .registerSingleton(
                                    "cacheDirectory",
                                    cacheDirectory
                            );
                });

        ConfigurableApplicationContext context = application
                .run(args);
        input
                .awaitEnd();
        System
                .exit(SpringApplication
                        .exit(context));
    }

    // 캐시 루트와 채널 하위 디렉터리 결정, 실패 시 stderr 안내와 종료 코드 1
    private static CacheDirectory cacheDirectoryOrExit() {

        try {
            return CacheDirectory
                    .resolve(
                            System
                                    .getenv(),
                            System
                                    .getProperty("os.name"),
                            System
                                    .getProperty("user.home")
                    )
                    .forChannel(UpdateProperties
                            .from(System
                                    .getenv())
                            .channelUrl());
        } catch (IllegalStateException exception) {
            System.err
                    .println("doclens-mcp: " + exception
                            .getMessage());
            System
                    .exit(1);

            throw exception;
        }
    }
}
