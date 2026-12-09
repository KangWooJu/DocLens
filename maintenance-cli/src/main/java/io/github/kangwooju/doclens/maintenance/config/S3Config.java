package io.github.kangwooju.doclens.maintenance.config;

import java.net.URI;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Lazy;

import software.amazon.awssdk.auth.credentials.ProfileCredentialsProvider;
import software.amazon.awssdk.core.checksums.RequestChecksumCalculation;
import software.amazon.awssdk.core.checksums.ResponseChecksumValidation;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3ClientBuilder;

/**
 * s3 모드에서만 만드는 S3 클라이언트, MCP 서버와 같은 profile 자격과 path-style endpoint
 */
@Configuration(proxyBeanMethods = false)
public class S3Config {

    // 지역과 profile이 없으면 IllegalStateException인 S3 클라이언트
    @Bean
    @Lazy
    S3Client s3Client(
            @Value("${DOCLENS_S3_REGION:}") String region,
            @Value("${DOCLENS_S3_PROFILE:}") String profile,
            @Value("${DOCLENS_S3_ENDPOINT:}") String endpoint
    ) {

        if (region
                .isBlank() || profile
                        .isBlank()) {
            throw new IllegalStateException("DOCLENS_S3_REGION and DOCLENS_S3_PROFILE are required for --mode=s3");
        }

        S3ClientBuilder builder = S3Client
                .builder()
                .region(Region
                        .of(region))
                .credentialsProvider(ProfileCredentialsProvider
                        .builder()
                        .profileName(profile)
                        .build())
                .httpClientBuilder(UrlConnectionHttpClient
                        .builder())
                .requestChecksumCalculation(RequestChecksumCalculation.WHEN_REQUIRED)
                .responseChecksumValidation(ResponseChecksumValidation.WHEN_REQUIRED)
                .overrideConfiguration(override -> override
                        .defaultProfileName(profile));

        if (endpoint
                .isBlank()) {
            builder
                    .endpointOverride(URI
                            .create("https://s3." + region + ".amazonaws.com"));
        } else {
            builder
                    .endpointOverride(URI
                            .create(endpoint))
                    .forcePathStyle(true);
        }

        return builder
                .build();
    }
}
