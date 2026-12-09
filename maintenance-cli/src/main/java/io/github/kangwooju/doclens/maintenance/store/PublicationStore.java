package io.github.kangwooju.doclens.maintenance.store;

import java.util.Optional;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Component;

import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import tools.jackson.databind.json.JsonMapper;

/**
 * S3 publications/발행 번호.json GET, MCP 서버처럼 GetObject만 씀
 */
@Component
public class PublicationStore {

    private final S3Client s3Client;

    private final JsonMapper jsonMapper;

    private final String bucket;

    /** 지연 생성 S3 클라이언트와 bucket */
    public PublicationStore(
            @Lazy S3Client s3Client,
            JsonMapper jsonMapper,
            @Value("${DOCLENS_S3_BUCKET:}") String bucket
    ) {

        this.s3Client = s3Client;
        this.jsonMapper = jsonMapper;
        this.bucket = bucket;
    }

    /** packs/packId/publications/발행 번호.json의 buildId, 404면 빈 값 */
    public Optional<String> buildId(
            String packId,
            long sequence
    ) {

        if (bucket
                .isBlank()) {
            throw new IllegalStateException("DOCLENS_S3_BUCKET is required for --mode=s3");
        }

        try {
            byte[] body = s3Client
                    .getObjectAsBytes(request -> request
                            .bucket(bucket)
                            .key("packs/" + packId + "/publications/" + sequence + ".json"))
                    .asByteArray();

            return Optional
                    .of(jsonMapper
                            .readTree(body)
                            .get("buildId")
                            .asString());
        } catch (NoSuchKeyException exception) {
            return Optional
                    .empty();
        }
    }
}
