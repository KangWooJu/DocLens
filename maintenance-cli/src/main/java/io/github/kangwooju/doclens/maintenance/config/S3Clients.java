package io.github.kangwooju.doclens.maintenance.config;

import java.net.URI;

import software.amazon.awssdk.auth.credentials.ProfileCredentialsProvider;
import software.amazon.awssdk.core.checksums.RequestChecksumCalculation;
import software.amazon.awssdk.core.checksums.ResponseChecksumValidation;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3ClientBuilder;

/**
 * s3 모드 S3 클라이언트, MCP 서버와 같은 profile 자격과 path-style endpoint
 */
public final class S3Clients {

    // 인스턴스 없음
    private S3Clients() {
    }

    /** bucket, 지역, profile이 없으면 IllegalStateException */
    public static S3Client create(Settings settings) {

        if (settings
                .s3Bucket()
                .isBlank()
                || settings
                        .s3Region()
                        .isBlank()
                || settings
                        .s3Profile()
                        .isBlank()) {
            throw new IllegalStateException("DOCLENS_S3_BUCKET, DOCLENS_S3_REGION and DOCLENS_S3_PROFILE are required for --mode=s3");
        }

        S3ClientBuilder builder = S3Client
                .builder()
                .region(Region
                        .of(settings
                                .s3Region()))
                .credentialsProvider(ProfileCredentialsProvider
                        .builder()
                        .profileName(settings
                                .s3Profile())
                        .build())
                .httpClientBuilder(UrlConnectionHttpClient
                        .builder())
                .requestChecksumCalculation(RequestChecksumCalculation.WHEN_REQUIRED)
                .responseChecksumValidation(ResponseChecksumValidation.WHEN_REQUIRED)
                .overrideConfiguration(override -> override
                        .defaultProfileName(settings
                                .s3Profile()));

        if (settings
                .s3Endpoint()
                .isBlank()) {
            builder
                    .endpointOverride(URI
                            .create("https://s3." + settings
                                    .s3Region() + ".amazonaws.com"));
        } else {
            builder
                    .endpointOverride(URI
                            .create(settings
                                    .s3Endpoint()))
                    .forcePathStyle(true);
        }

        return builder
                .build();
    }
}
