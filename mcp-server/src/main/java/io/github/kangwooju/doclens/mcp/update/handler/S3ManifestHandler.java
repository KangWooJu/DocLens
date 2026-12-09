package io.github.kangwooju.doclens.mcp.update.handler;

import java.io.IOException;
import java.io.OutputStream;
import java.net.URI;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;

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
@RequiredArgsConstructor
public class S3ManifestHandler implements PackSourceHandler {

    /** 재시도 전략의 최대 시도 수(첫 시도 포함) */
    public static final int MAX_ATTEMPTS = 2;

    private final UpdateProperties updateProperties;

    private final AtomicReference<S3Client> client = new AtomicReference<>();

    /** S3 key 본문 GET, S3 오류 응답은 그 상태 코드와 오류 코드 */
    @Override
    public S3Reply get(
            String key,
            OutputStream sink,
            long maxBytes,
            long deadlineNanos
    ) {

        Duration timeout = PackSourceHandler
                .callTimeout(deadlineNanos);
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
            PackSourceHandler
                    .copy(
                            body,
                            body::abort,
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
