package io.github.kangwooju.doclens.mcp.update.handler;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManagerFactory;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;

import io.github.kangwooju.doclens.mcp.update.Publications.Published;
import io.github.kangwooju.doclens.mcp.update.dto.UpdateProperties;

/**
 * 시험 안에서 띄우는 가짜 GitHub Release 채널, 루프백 HTTPS와 keytool로 만든 127.0.0.1 시험 인증서
 * 경로별 본문과 리다이렉트, 등록하지 않은 경로는 404
 * 시작하면 기본 HTTPS 소켓 팩토리를 시험 인증서를 믿는 것으로 바꾸고 close에서 되돌림
 */
public final class FakeChannel implements AutoCloseable {

    /** 시험 서버 호스트 */
    public static final String HOST = "127.0.0.1";

    /** 채널 URL 경로 */
    public static final String RELEASES = "/KangWooJu/DocLens/releases/download";

    private static final String PASSWORD = "changeit";

    private static SSLContext sslContext;

    // 응답 하나, location이 있으면 리다이렉트
    private record Reply(
            int status,
            byte[] body,
            String location
    ) {
    }

    private final HttpsServer server;

    private final ExecutorService executor = Executors
            .newCachedThreadPool();

    private final Map<String, Reply> replies = new ConcurrentHashMap<>();

    private final List<String> requests = new CopyOnWriteArrayList<>();

    private final SSLSocketFactory savedFactory;

    /** 루프백 임의 포트에서 시작 */
    public FakeChannel() throws IOException {

        SSLContext context = sslContext();

        server = HttpsServer
                .create(
                        new InetSocketAddress(
                                InetAddress
                                        .getByName(HOST),
                                0
                        ),
                        0
                );
        server
                .setHttpsConfigurator(new HttpsConfigurator(context));
        server
                .createContext(
                        "/",
                        this::handle
                );
        server
                .setExecutor(executor);
        server
                .start();
        savedFactory = HttpsURLConnection
                .getDefaultSSLSocketFactory();
        HttpsURLConnection
                .setDefaultSSLSocketFactory(context
                        .getSocketFactory());
    }

    /** https://127.0.0.1:<port> */
    public String origin() {

        return "https://" + HOST + ":" + server
                .getAddress()
                .getPort();
    }

    /** 끝에 /가 없는 채널 URL */
    public String channelUrl() {

        return origin() + RELEASES;
    }

    /** 채널 URL만 준 설정 */
    public UpdateProperties properties(String... packs) {

        return UpdateProperties
                .from(Map
                        .of(
                                "DOCLENS_CHANNEL_URL",
                                channelUrl() + "/",
                                "DOCLENS_UPDATE_TIMEOUT",
                                "10s",
                                "DOCLENS_PACKS",
                                String
                                        .join(
                                                ",",
                                                packs
                                        )
                        ));
    }

    /** 이 서버를 채널 호스트와 자산 호스트로 쓰는 Handler */
    public ReleaseChannelHandler handler(UpdateProperties properties) {

        return new ReleaseChannelHandler(
                properties,
                HOST,
                Set
                        .of(HOST)
        );
    }

    /** 경로의 정상 본문 */
    public void object(
            String path,
            byte[] body
    ) {

        replies
                .put(
                        path,
                        new Reply(
                                200,
                                body,
                                null
                        )
                );
    }

    /** 경로의 오류 응답 */
    public void error(
            String path,
            int status
    ) {

        replies
                .put(
                        path,
                        new Reply(
                                status,
                                new byte[0],
                                null
                        )
                );
    }

    /** 경로에서 location으로 가는 302, location이 null이면 Location 헤더 없음 */
    public void redirect(
            String path,
            String location
    ) {

        replies
                .put(
                        path,
                        new Reply(
                                302,
                                new byte[0],
                                location
                        )
                );
    }

    /** manifest 정상 발행, Pack은 /assets로 리다이렉트 뒤 받음 */
    public void publish(Published published) {

        publish(
                published,
                published
                        .pack()
        );
    }

    /** manifest는 바로, manifest objectKey의 Pack 자산은 /assets로 302 뒤 packBody */
    public void publish(
            Published published,
            byte[] packBody
    ) {

        String[] key = ((String) published
                .manifest()
                .get("objectKey"))
                .split("/");
        String asset = key[2] + "." + key[3];
        String release = RELEASES + "/pack-" + published
                .packId();

        object(
                release + "/publication-" + published
                        .sequence() + ".json",
                published
                        .manifestBytes()
        );
        redirect(
                release + "/" + asset,
                origin() + "/assets/" + asset + "?sig=test"
        );
        object(
                "/assets/" + asset,
                packBody
        );
    }

    /** 받은 GET 경로 순서, query 제외 */
    public List<String> requests() {

        return List
                .copyOf(requests);
    }

    /** 서버 종료와 기본 HTTPS 소켓 팩토리 되돌리기 */
    @Override
    public void close() {

        HttpsURLConnection
                .setDefaultSSLSocketFactory(savedFactory);
        server
                .stop(0);
        executor
                .shutdownNow();
    }

    // 등록한 응답 쓰기, 없으면 404
    private void handle(HttpExchange exchange) throws IOException {

        String path = exchange
                .getRequestURI()
                .getPath();
        requests
                .add(path);
        Reply reply = replies
                .getOrDefault(
                        path,
                        new Reply(
                                404,
                                new byte[0],
                                null
                        )
                );

        if (reply
                .location() != null) {
            exchange
                    .getResponseHeaders()
                    .add(
                            "Location",
                            reply
                                    .location()
                    );
        }

        exchange
                .sendResponseHeaders(
                        reply
                                .status(),
                        reply
                                .body().length == 0
                                        ? -1
                                        : reply
                                                .body().length
                );

        try (OutputStream body = exchange
                .getResponseBody()) {
            body
                    .write(reply
                            .body());
        }
    }

    // keytool로 한 번 만든 시험 인증서의 TLS 문맥, 서버 키와 클라이언트 신뢰에 함께 사용
    private static synchronized SSLContext sslContext() throws IOException {

        if (sslContext != null) {
            return sslContext;
        }

        Path directory = Files
                .createTempDirectory("doclens-channel");
        Path store = directory
                .resolve("channel.p12");

        try {
            Process process = new ProcessBuilder(
                    Path
                            .of(
                                    System
                                            .getProperty("java.home"),
                                    "bin",
                                    "keytool"
                            )
                            .toString(),
                    "-genkeypair",
                    "-alias",
                    "channel",
                    "-keyalg",
                    "EC",
                    "-dname",
                    "CN=" + HOST,
                    "-ext",
                    "SAN=ip:" + HOST,
                    "-validity",
                    "2",
                    "-storetype",
                    "PKCS12",
                    "-keystore",
                    store
                            .toString(),
                    "-storepass",
                    PASSWORD,
                    "-keypass",
                    PASSWORD
            )
                    .redirectErrorStream(true)
                    .start();
            byte[] output = process
                    .getInputStream()
                    .readAllBytes();

            if (process
                    .waitFor() != 0) {
                throw new IOException("keytool failed: " + new String(output));
            }

            KeyStore keyStore = KeyStore
                    .getInstance("PKCS12");

            try (InputStream input = Files
                    .newInputStream(store)) {
                keyStore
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
                            keyStore,
                            PASSWORD
                                    .toCharArray()
                    );
            TrustManagerFactory trust = TrustManagerFactory
                    .getInstance(TrustManagerFactory
                            .getDefaultAlgorithm());
            trust
                    .init(keyStore);
            SSLContext context = SSLContext
                    .getInstance("TLS");
            context
                    .init(
                            keys
                                    .getKeyManagers(),
                            trust
                                    .getTrustManagers(),
                            null
                    );
            sslContext = context;

            return context;
        } catch (GeneralSecurityException exception) {
            throw new IOException(exception);
        } catch (InterruptedException exception) {
            Thread
                    .currentThread()
                    .interrupt();

            throw new IOException(exception);
        } finally {
            Files
                    .deleteIfExists(store);
            Files
                    .deleteIfExists(directory);
        }
    }
}
