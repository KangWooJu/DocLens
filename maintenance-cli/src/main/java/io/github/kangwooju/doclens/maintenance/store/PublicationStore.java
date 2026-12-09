package io.github.kangwooju.doclens.maintenance.store;

import java.util.Optional;

import io.github.kangwooju.doclens.maintenance.helper.Json;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;

/**
 * S3 publications/발행 번호.json GET, MCP 서버처럼 GetObject만 씀
 */
public final class PublicationStore {

    private final S3Client s3Client;

    private final String bucket;

    /** 클라이언트와 bucket */
    public PublicationStore(
            S3Client s3Client,
            String bucket
    ) {

        this.s3Client = s3Client;
        this.bucket = bucket;
    }

    /** packs/packId/publications/발행 번호.json의 buildId, 404면 빈 값 */
    public Optional<String> buildId(
            String packId,
            long sequence
    ) {

        try {
            byte[] body = s3Client
                    .getObjectAsBytes(request -> request
                            .bucket(bucket)
                            .key("packs/" + packId + "/publications/" + sequence + ".json"))
                    .asByteArray();

            return Optional
                    .of(Json.MAPPER
                            .readTree(body)
                            .get("buildId")
                            .asString());
        } catch (NoSuchKeyException exception) {
            return Optional
                    .empty();
        }
    }
}
