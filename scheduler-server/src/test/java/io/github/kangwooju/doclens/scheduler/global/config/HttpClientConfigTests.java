package io.github.kangwooju.doclens.scheduler.global.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.List;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLHandshakeException;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.ssl.SslAutoConfiguration;
import org.springframework.boot.ssl.NoSuchSslBundleException;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;

@DisplayName("내부 CA SSL bundle을 쓰는 수신자 client")
class HttpClientConfigTests {

    private static final String PASSWORD = "changeit";

    private static final String BUNDLE = "doclens.scheduler.ssl-bundle=internal";

    @TempDir
    static Path directory;

    private static HttpsServer server;

    private static String trustStore;

    private static int port;

    // localhost SAN 인증서, 그 인증서를 신뢰 저장소로 쓰는 PEM, /healthz 200 HTTPS 서버
    @BeforeAll
    static void startServer() throws Exception {

        Path keystore = directory
                .resolve("server.p12");
        Path certificate = directory
                .resolve("ca.pem");
        keytool(
                "-genkeypair",
                "-alias",
                "server",
                "-keyalg",
                "EC",
                "-groupname",
                "secp256r1",
                "-dname",
                "CN=localhost",
                "-ext",
                "san=dns:localhost",
                "-validity",
                "2",
                "-storetype",
                "PKCS12",
                "-keystore",
                keystore
                        .toString(),
                "-storepass",
                PASSWORD,
                "-keypass",
                PASSWORD
        );
        keytool(
                "-exportcert",
                "-rfc",
                "-alias",
                "server",
                "-keystore",
                keystore
                        .toString(),
                "-storepass",
                PASSWORD,
                "-file",
                certificate
                        .toString()
        );
        trustStore = "spring.ssl.bundle.pem.internal.truststore.certificate=file:" + certificate;

        server = HttpsServer
                .create(
                        new InetSocketAddress(
                                InetAddress
                                        .getLoopbackAddress(),
                                0
                        ),
                        0
                );
        server
                .setHttpsConfigurator(new HttpsConfigurator(serverContext(keystore)));
        server
                .createContext(
                        "/healthz",
                        exchange -> {
                            byte[] body = "ok"
                                    .getBytes(StandardCharsets.UTF_8);
                            exchange
                                    .sendResponseHeaders(
                                            200,
                                            body.length
                                    );

                            try (OutputStream output = exchange
                                    .getResponseBody()) {
                                output
                                        .write(body);
                            }
                        }
                );
        server
                .start();
        port = server
                .getAddress()
                .getPort();
    }

    // HTTPS 서버 정지, 기동 전에 실패했으면 건너뜀
    @AfterAll
    static void stopServer() {

        if (server != null) {
            server
                    .stop(0);
        }
    }

    @Test
    @DisplayName("ssl-bundle을 준 세 client 모두 내부 CA 인증서를 신뢰해 200")
    void bundleTrustsInternalCa() {

        runner(
                "https://localhost:" + port,
                BUNDLE,
                trustStore
        )
                .run(context -> {
                    for (String name : List
                            .of(
                                    "collectorClient",
                                    "pipelineClient",
                                    "pipelineProcessClient"
                            )) {
                        int status = context
                                .getBean(
                                        name,
                                        RestClient.class
                                )
                                .get()
                                .uri("/healthz")
                                .retrieve()
                                .toBodilessEntity()
                                .getStatusCode()
                                .value();

                        assertThat(status)
                                .as(name)
                                .isEqualTo(200);
                    }
                });
    }

    @Test
    @DisplayName("ssl-bundle이 없는 client는 내부 CA를 몰라 handshake 실패")
    void noBundleFailsHandshake() {

        runner("https://localhost:" + port)
                .run(context -> assertHandshakeFails(context
                        .getBean(
                                "pipelineClient",
                                RestClient.class
                        )));
    }

    @Test
    @DisplayName("ssl-bundle을 줘도 인증서 SAN과 다른 host 이름은 handshake 실패")
    void bundleKeepsHostnameVerification() {

        runner(
                "https://127.0.0.1:" + port,
                BUNDLE,
                trustStore
        )
                .run(context -> assertHandshakeFails(context
                        .getBean(
                                "collectorClient",
                                RestClient.class
                        )));
    }

    @Test
    @DisplayName("없는 bundle 이름은 context 기동 실패")
    void unknownBundleFailsStartup() {

        runner(
                "https://localhost:" + port,
                "doclens.scheduler.ssl-bundle=missing"
        )
                .run(context -> {
                    assertThat(context)
                            .hasFailed();
                    assertThat(NestedExceptionUtils
                            .getRootCause(context
                                    .getStartupFailure()))
                            .isInstanceOf(NoSuchSslBundleException.class);
                });
    }

    @Test
    @DisplayName("ssl-bundle이 있는데 collector나 pipeline 주소가 http면 context 기동 실패")
    void bundleRejectsPlainUrl() {

        for (String plain : List
                .of(
                        "doclens.scheduler.collector-url=http://localhost:1",
                        "doclens.scheduler.pipeline-url=http://localhost:1"
                )) {
            runner(
                    "https://localhost:" + port,
                    BUNDLE,
                    trustStore,
                    plain
            )
                    .run(context -> {
                        assertThat(context)
                                .as(plain)
                                .hasFailed();
                        assertThat(NestedExceptionUtils
                                .getRootCause(context
                                        .getStartupFailure()))
                                .isInstanceOf(IllegalStateException.class)
                                .hasMessageContaining("ssl-bundle requires an https url");
                    });
        }
    }

    // GET /healthz가 TLS handshake 실패로 끝남
    private static void assertHandshakeFails(RestClient client) {

        assertThatThrownBy(() -> client
                .get()
                .uri("/healthz")
                .retrieve()
                .toBodilessEntity())
                .isInstanceOf(ResourceAccessException.class)
                .hasCauseInstanceOf(SSLHandshakeException.class);
    }

    // application.yaml 없이 client 설정값 전체를 준 runner, 뒤 값이 앞 값을 덮음
    private static ApplicationContextRunner runner(
            String url,
            String... extra
    ) {

        List<String> values = new ArrayList<>(List
                .of(
                        "doclens.scheduler.token=t",
                        "doclens.scheduler.connect-timeout=1s",
                        "doclens.scheduler.read-timeout=3s",
                        "doclens.scheduler.process-read-timeout=5s",
                        "doclens.scheduler.collector-url=" + url,
                        "doclens.scheduler.pipeline-url=" + url
                ));
        values
                .addAll(List
                        .of(extra));

        return new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations
                        .of(SslAutoConfiguration.class))
                .withUserConfiguration(
                        SchedulerConfig.class,
                        HttpClientConfig.class
                )
                .withPropertyValues(values
                        .toArray(String[]::new));
    }

    // keystore 인증서를 쓰는 서버 TLS context
    private static SSLContext serverContext(Path keystore) throws Exception {

        KeyStore store = KeyStore
                .getInstance("PKCS12");

        try (InputStream input = new FileInputStream(keystore
                .toFile())) {
            store
                    .load(
                            input,
                            PASSWORD
                                    .toCharArray()
                    );
        }

        KeyManagerFactory keys = KeyManagerFactory
                .getInstance(KeyManagerFactory
                        .getDefaultAlgorithm());
        keys
                .init(
                        store,
                        PASSWORD
                                .toCharArray()
                );
        SSLContext context = SSLContext
                .getInstance("TLS");
        context
                .init(
                        keys
                                .getKeyManagers(),
                        null,
                        null
                );

        return context;
    }

    // 실행 중인 JDK의 keytool, 출력이 작아 종료를 먼저 기다림
    private static void keytool(String... args) throws IOException, InterruptedException {

        List<String> command = new ArrayList<>();
        command
                .add(Path
                        .of(
                                System
                                        .getProperty("java.home"),
                                "bin",
                                "keytool"
                        )
                        .toString());
        command
                .addAll(List
                        .of(args));
        Process process = new ProcessBuilder(command)
                .redirectErrorStream(true)
                .start();
        int exit = process
                .waitFor();
        String output = new String(
                process
                        .getInputStream()
                        .readAllBytes(),
                StandardCharsets.UTF_8
        );

        assertThat(exit)
                .as(output)
                .isZero();
    }
}
