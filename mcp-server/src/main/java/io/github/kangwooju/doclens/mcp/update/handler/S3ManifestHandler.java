package io.github.kangwooju.doclens.mcp.update.handler;

import java.io.IOException;
import java.io.OutputStream;
import java.net.URI;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;

import org.springframework.stereotype.Component;

import io.github.kangwooju.doclens.mcp.update.dto.S3Reply;
import io.github.kangwooju.doclens.mcp.update.dto.UpdateProperties;
import io.github.kangwooju.doclens.mcp.update.exception.PackUpdateException;
import io.github.kangwooju.doclens.mcp.update.type.UpdateFailure;
import lombok.RequiredArgsConstructor;
import software.amazon.awssdk.auth.credentials.ProfileCredentialsProvider;
import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.core.checksums.RequestChecksumCalculation;
import software.amazon.awssdk.core.checksums.ResponseChecksumValidation;
import software.amazon.awssdk.core.exception.ApiCallTimeoutException;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3ClientBuilder;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.S3Exception;

/**
 * S3 GET 하나를 응답 코드로 바꾸는 Handler, SDK client는 여기에만
 * 자격은 DOCLENS_S3_PROFILE의 profile만, 기본 자격 체인과 AWS_PROFILE은 쓰지 않음
 */
@Component
@RequiredArgsConstructor
public class S3ManifestHandler implements AutoCloseable {

    /** S3 호출 하나의 상한, 남은 전체 시간이 더 짧으면 그 시간 */
    public static final Duration CALL_TIMEOUT = Duration
            .ofSeconds(20);

    /** 응답이 멈춘 소켓을 끊는 시간 */
    public static final Duration SOCKET_TIMEOUT = Duration
            .ofSeconds(10);

    /** 재시도 전략의 최대 시도 수(첫 시도 포함) */
    public static final int MAX_ATTEMPTS = 2;

    private static final int BUFFER_BYTES = 64 * 1024;

    private final UpdateProperties updateProperties;

    private final AtomicReference<S3Client> client = new AtomicReference<>();

    /**
     * key 본문을 sink에 쓰기, 성공이면 200, S3 오류 응답이면 그 상태 코드와 오류 코드
     * 매 read마다 전체 상한과 취소를 확인하고, maxBytes를 넘거나 상한에 닿으면 연결을 끊고 실패
     */
    public S3Reply get(
            String key,
            OutputStream sink,
            long maxBytes,
            long deadlineNanos
    ) {

        Duration timeout = callTimeout(deadlineNanos);
        S3Client s3 = client();
        GetObjectRequest request = GetObjectRequest
                .builder()
                .bucket(updateProperties
                        .s3()
                        .bucket())
                .key(key)
                .overrideConfiguration(override -> override
                        .apiCallTimeout(timeout))
                .build();

        try (ResponseInputStream<GetObjectResponse> body = s3
                .getObject(request)) {
            copy(
                    body,
                    sink,
                    maxBytes,
                    deadlineNanos,
                    key
            );

            return S3Reply
                    .ok();
        } catch (S3Exception exception) {
            return new S3Reply(
                    exception
                            .statusCode(),
                    exception
                            .awsErrorDetails() == null
                                    ? null
                                    : exception
                                            .awsErrorDetails()
                                            .errorCode()
            );
        } catch (ApiCallTimeoutException exception) {
            throw new PackUpdateException(
                    UpdateFailure.TIMEOUT,
                    "s3 call timed out: " + key,
                    exception
            );
        } catch (SdkException | IOException exception) {
            throw new PackUpdateException(
                    UpdateFailure.S3_ERROR,
                    "s3 get failed: " + key,
                    exception
            );
        }
    }

    /** 만든 SDK client 닫기 */
    @Override
    public void close() {

        S3Client created = client
                .getAndSet(null);

        if (created != null) {
            created
                    .close();
        }
    }

    // 본문 복사, maxBytes까지만 쓰고 maxBytes + 1에 닿거나 상한, 취소면 abort
    private static void copy(
            ResponseInputStream<GetObjectResponse> body,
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
                body
                        .abort();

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
                body
                        .abort();

                throw new PackUpdateException(
                        UpdateFailure.WRITE_FAILED,
                        "cannot write " + key + " locally",
                        exception
                );
            }

            if (total > maxBytes) {
                body
                        .abort();

                throw new PackUpdateException(
                        UpdateFailure.TOO_LARGE,
                        key + " is longer than " + maxBytes + " bytes"
                );
            }
        }
    }

    // min(호출 상한, 남은 전체 시간), 남은 시간이 없거나 스레드가 취소됐으면 TIMEOUT
    private static Duration callTimeout(long deadlineNanos) {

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

    // 처음 쓸 때 만드는 client, region과 profile이 없으면 CONFIG_INVALID, 시험에서 구성 확인용
    S3Client client() {

        S3Client existing = client
                .get();

        if (existing != null) {
            return existing;
        }

        S3Client created = build(updateProperties);

        if (!client
                .compareAndSet(
                        null,
                        created
                )) {
            created
                    .close();

            return client
                    .get();
        }

        return created;
    }

    // profile 자격과 SDK 기본 profile 고정(자격 없으면 CONFIG_INVALID), endpoint 코드 고정으로 설정된 endpoint URL 무시, 최대 2회 시도
    private static S3Client build(UpdateProperties properties) {

        UpdateProperties.S3 s3 = properties
                .s3();

        if (properties
                .update()
                .invalidValue() != null) {
            throw new PackUpdateException(
                    UpdateFailure.CONFIG_INVALID,
                    "DOCLENS_UPDATE_TIMEOUT is not a positive duration: " + properties
                            .update()
                            .invalidValue()
            );
        }

        if (blank(s3
                .region())) {
            throw new PackUpdateException(
                    UpdateFailure.CONFIG_INVALID,
                    "DOCLENS_S3_REGION is required when DOCLENS_S3_BUCKET is set"
            );
        }

        if (blank(s3
                .profile())) {
            throw new PackUpdateException(
                    UpdateFailure.CONFIG_INVALID,
                    "DOCLENS_S3_PROFILE is required when DOCLENS_S3_BUCKET is set"
            );
        }

        ProfileCredentialsProvider credentials = ProfileCredentialsProvider
                .builder()
                .profileName(s3
                        .profile())
                .build();

        try {
            credentials
                    .resolveCredentials();
        } catch (SdkException exception) {
            throw new PackUpdateException(
                    UpdateFailure.CONFIG_INVALID,
                    "no credentials for DOCLENS_S3_PROFILE " + s3
                            .profile(),
                    exception
            );
        }

        S3ClientBuilder builder = S3Client
                .builder()
                .region(Region
                        .of(s3
                                .region()))
                .credentialsProvider(credentials)
                .httpClientBuilder(UrlConnectionHttpClient
                        .builder()
                        .connectionTimeout(SOCKET_TIMEOUT)
                        .socketTimeout(SOCKET_TIMEOUT))
                .requestChecksumCalculation(RequestChecksumCalculation.WHEN_REQUIRED)
                .responseChecksumValidation(ResponseChecksumValidation.WHEN_REQUIRED)
                .overrideConfiguration(override -> override
                        .defaultProfileName(s3
                                .profile())
                        .retryStrategy(retry -> retry
                                .maxAttempts(MAX_ATTEMPTS)));

        try {
            if (blank(s3
                    .endpoint())) {
                builder
                        .endpointOverride(URI
                                .create("https://s3." + s3
                                        .region() + ".amazonaws.com"));
            } else {
                builder
                        .endpointOverride(URI
                                .create(s3
                                        .endpoint()))
                        .forcePathStyle(true);
            }
        } catch (IllegalArgumentException exception) {
            throw new PackUpdateException(
                    UpdateFailure.CONFIG_INVALID,
                    "DOCLENS_S3_ENDPOINT or DOCLENS_S3_REGION does not form a valid URI",
                    exception
            );
        }

        return builder
                .build();
    }

    // null이거나 공백만인 문자열 여부
    private static boolean blank(String value) {

        return value == null || value
                .isBlank();
    }
}
