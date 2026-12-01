package io.github.kangwooju.doclens.mcp.update;

import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

/**
 * 시험 안에서 띄우는 가짜 S3, path-style GET만, 서명 검사 없음
 * key별 본문, S3 XML 오류 본문과 상태 코드, 느린 본문, 잘린 본문
 * 없는 key는 기본으로 403 AccessDenied(ListBucket 없는 실제 AWS와 같음)
 */
public final class FakeS3 implements AutoCloseable {

    /** 시험 버킷 */
    public static final String BUCKET = "doclens";

    /** 시험 자격 파일의 profile 이름 */
    public static final String PROFILE = "doclens-test";

    private static final Path CREDENTIALS;

    private static final Path CONFIG;

    static {
        try {
            Path directory = Files
                    .createTempDirectory("doclens-aws");
            CREDENTIALS = Files
                    .writeString(
                            directory
                                    .resolve("credentials"),
                            "[" + PROFILE + "]\naws_access_key_id = test\naws_secret_access_key = test\n"
                                    + "[other]\naws_access_key_id = other\naws_secret_access_key = other\n"
                    );
            CONFIG = Files
                    .writeString(
                            directory
                                    .resolve("config"),
                            ""
                    );
            System
                    .setProperty(
                            "aws.sharedCredentialsFile",
                            CREDENTIALS
                                    .toString()
                    );
            System
                    .setProperty(
                            "aws.configFile",
                            CONFIG
                                    .toString()
                    );
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }

    // 응답 하나, declaredLength가 본문보다 길면 잘린 본문, chunkDelayMillis가 0보다 크면 조각마다 지연
    private record Reply(
            int status,
            byte[] body,
            String contentType,
            long declaredLength,
            int chunkBytes,
            long chunkDelayMillis
    ) {
    }

    private final HttpServer server;

    private final ExecutorService executor = Executors
            .newCachedThreadPool();

    private final Map<String, Reply> replies = new ConcurrentHashMap<>();

    private final List<String> requests = new CopyOnWriteArrayList<>();

    private volatile Reply missing = error(
            403,
            "AccessDenied"
    );

    /** 루프백 임의 포트에서 시작 */
    public FakeS3() throws IOException {

        server = HttpServer
                .create(
                        new InetSocketAddress(
                                InetAddress
                                        .getLoopbackAddress(),
                                0
                        ),
                        0
                );
        server
                .createContext(
                        "/",
                        this::handle
                );
        server
                .setExecutor(executor);
        server
                .start();
    }

    /** 시험 자격 파일(자식 JVM의 AWS_SHARED_CREDENTIALS_FILE) */
    public static Path credentialsFile() {

        return CREDENTIALS;
    }

    /** 빈 AWS config 파일(자식 JVM의 AWS_CONFIG_FILE) */
    public static Path configFile() {

        return CONFIG;
    }

    /** endpoint URL */
    public String endpoint() {

        return "http://127.0.0.1:" + server
                .getAddress()
                .getPort();
    }

    /** key의 정상 본문 */
    public void object(
            String key,
            byte[] body
    ) {

        replies
                .put(
                        key,
                        new Reply(
                                200,
                                body,
                                "application/octet-stream",
                                body.length,
                                body.length,
                                0
                        )
                );
    }

    /** key의 S3 XML 오류 응답 */
    public void error(
            String key,
            int status,
            String code
    ) {

        replies
                .put(
                        key,
                        error(
                                status,
                                code
                        )
                );
    }

    /** 등록하지 않은 key의 오류 응답 */
    public void missing(
            int status,
            String code
    ) {

        missing = error(
                status,
                code
        );
    }

    /** 전체 길이를 알리고 앞부분만 보낸 뒤 연결을 끊는 본문 */
    public void truncated(
            String key,
            byte[] body,
            int sentBytes
    ) {

        byte[] sent = new byte[sentBytes];
        System
                .arraycopy(
                        body,
                        0,
                        sent,
                        0,
                        sentBytes
                );
        replies
                .put(
                        key,
                        new Reply(
                                200,
                                sent,
                                "application/octet-stream",
                                body.length,
                                sentBytes,
                                0
                        )
                );
    }

    /** 조각마다 지연하는 느린 본문 */
    public void slow(
            String key,
            byte[] body,
            int chunkBytes,
            long chunkDelayMillis
    ) {

        replies
                .put(
                        key,
                        new Reply(
                                200,
                                body,
                                "application/octet-stream",
                                body.length,
                                chunkBytes,
                                chunkDelayMillis
                        )
                );
    }

    /** 받은 GET의 key 순서 */
    public List<String> requests() {

        return List
                .copyOf(requests);
    }

    /** 서버 종료 */
    @Override
    public void close() {

        server
                .stop(0);
        executor
                .shutdownNow();
    }

    // S3 형식 XML 오류 응답
    private static Reply error(
            int status,
            String code
    ) {

        byte[] body = ("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<Error><Code>" + code
                + "</Code><Message>" + code + "</Message><RequestId>test</RequestId></Error>")
                .getBytes(StandardCharsets.UTF_8);

        return new Reply(
                status,
                body,
                "application/xml",
                body.length,
                body.length,
                0
        );
    }

    // /<bucket>/<key> GET 응답
    private void handle(HttpExchange exchange) throws IOException {

        String path = exchange
                .getRequestURI()
                .getPath();
        String prefix = "/" + BUCKET + "/";

        if (!"GET"
                .equals(exchange
                        .getRequestMethod()) || !path
                                .startsWith(prefix)) {
            exchange
                    .sendResponseHeaders(
                            405,
                            -1
                    );
            exchange
                    .close();
            return;
        }

        String key = path
                .substring(prefix
                        .length());
        requests
                .add(key);
        Reply reply = replies
                .getOrDefault(
                        key,
                        missing
                );

        exchange
                .getResponseHeaders()
                .add(
                        "Content-Type",
                        reply
                                .contentType()
                );
        exchange
                .sendResponseHeaders(
                        reply
                                .status(),
                        reply
                                .declaredLength()
                );

        OutputStream body = exchange
                .getResponseBody();

        try {
            for (int offset = 0; offset < reply
                    .body().length; offset += reply
                            .chunkBytes()) {
                body
                        .write(
                                reply
                                        .body(),
                                offset,
                                Math
                                        .min(
                                                reply
                                                        .chunkBytes(),
                                                reply
                                                        .body().length - offset
                                        )
                        );
                body
                        .flush();

                if (reply
                        .chunkDelayMillis() > 0) {
                    Thread
                            .sleep(reply
                                    .chunkDelayMillis());
                }
            }
        } catch (IOException | InterruptedException exception) {
            exchange
                    .close();
            return;
        }

        if (reply
                .declaredLength() > reply
                        .body().length) {
            // 처리기 밖으로 던져 서버가 연결을 끊게 함
            throw new IOException("truncated by the fake server");
        }

        body
                .close();
    }
}
