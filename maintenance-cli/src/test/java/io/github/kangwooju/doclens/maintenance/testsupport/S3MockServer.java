package io.github.kangwooju.doclens.maintenance.testsupport;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import org.testcontainers.containers.GenericContainer;

import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;

/**
 * 시험 bucket이 미리 있는 S3Mock 컨테이너와 CLI용 자격 증명 파일
 */
public final class S3MockServer implements AutoCloseable {

    /** 컨테이너가 시작할 때 만드는 bucket */
    public static final String BUCKET = "doclens";

    /** CLI가 쓰는 자격 증명 profile 이름 */
    public static final String PROFILE = "doclens-ops";

    private static final String IMAGE = "adobe/s3mock:5.2.3@sha256:ab01a6946750f451ca215a47e91030695b260e4003b8a5a6201d25029b8fca92";

    private static final String CREDENTIAL = "local";

    private static final int PORT = 9090;

    private final GenericContainer<?> container;

    private final S3Client client;

    // 시작한 컨테이너와 시험 클라이언트
    private S3MockServer(GenericContainer<?> container) {

        this.container = container;
        this.client = S3Client
                .builder()
                .endpointOverride(endpoint())
                .region(Region.US_EAST_1)
                .forcePathStyle(true)
                .httpClientBuilder(UrlConnectionHttpClient
                        .builder())
                .credentialsProvider(StaticCredentialsProvider
                        .create(AwsBasicCredentials
                                .create(
                                        CREDENTIAL,
                                        CREDENTIAL
                                )))
                .build();
    }

    /** 새 컨테이너 시작 */
    public static S3MockServer start() {

        GenericContainer<?> container = new GenericContainer<>(IMAGE)
                .withExposedPorts(PORT)
                .withEnv(
                        "COM_ADOBE_TESTING_S3MOCK_STORE_INITIAL_BUCKETS",
                        BUCKET
                );
        container
                .start();

        return new S3MockServer(container);
    }

    /** HTTP endpoint */
    public URI endpoint() {

        return URI
                .create("http://" + container
                        .getHost() + ":" + container
                                .getMappedPort(PORT));
    }

    /** packs/<packId>/publications/<n>.json 객체, CLI가 읽는 buildId와 발행 번호만 실제 값 */
    public void putPublication(
            String packId,
            long sequence,
            String buildId
    ) {

        String body = "{\"buildId\":\"" + buildId + "\",\"packId\":\"" + packId + "\",\"publicationSequence\":" + sequence + ",\"schemaVersion\":1}";
        client
                .putObject(
                        request -> request
                                .bucket(BUCKET)
                                .key("packs/" + packId + "/publications/" + sequence + ".json"),
                        RequestBody
                                .fromString(body)
                );
    }

    /** 발행 객체 삭제 */
    public void deletePublication(
            String packId,
            long sequence
    ) {

        client
                .deleteObject(request -> request
                        .bucket(BUCKET)
                        .key("packs/" + packId + "/publications/" + sequence + ".json"));
    }

    /** CLI s3 모드 환경 변수, 자격 증명과 config 파일은 directory 아래에 새로 씀 */
    public Map<String, String> env(Path directory) {

        Path credentials = directory
                .resolve("credentials");
        Path config = directory
                .resolve("config");

        try {
            Files
                    .writeString(
                            credentials,
                            "[" + PROFILE + "]\naws_access_key_id = " + CREDENTIAL + "\naws_secret_access_key = " + CREDENTIAL + "\n"
                    );
            Files
                    .writeString(
                            config,
                            ""
                    );
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }

        return Map
                .of(
                        "AWS_SHARED_CREDENTIALS_FILE",
                        credentials
                                .toString(),
                        "AWS_CONFIG_FILE",
                        config
                                .toString(),
                        "DOCLENS_S3_BUCKET",
                        BUCKET,
                        "DOCLENS_S3_REGION",
                        "us-east-1",
                        "DOCLENS_S3_PROFILE",
                        PROFILE,
                        "DOCLENS_S3_ENDPOINT",
                        endpoint()
                                .toString()
                );
    }

    /** 클라이언트와 컨테이너 종료 */
    @Override
    public void close() {

        client
                .close();
        container
                .stop();
    }
}
