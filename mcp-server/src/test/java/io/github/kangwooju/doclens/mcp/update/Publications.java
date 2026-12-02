package io.github.kangwooju.doclens.mcp.update;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import io.github.kangwooju.doclens.core.pack.dto.PackWriteResult;
import io.github.kangwooju.doclens.core.pack.fixture.TestPacks;
import tools.jackson.databind.json.JsonMapper;

/**
 * 시험용 발행 Pack과 publication manifest
 * 가짜 S3에 올리거나 캐시에 설치한 상태로 놓는 도우미
 */
public final class Publications {

    /** 시험 packId(계약 모양) */
    public static final String PACK_ID = "spring-boot-4.0.0";

    private static final JsonMapper JSON = JsonMapper
            .builder()
            .build();

    // 정적 도우미 전용
    private Publications() {
    }

    /** 발행 하나의 Pack bytes와 manifest 필드 */
    public record Published(
            String packId,
            String buildId,
            long sequence,
            byte[] pack,
            String checksum,
            Map<String, Object> manifest
    ) {

        /** checksum hex */
        public String hex() {

            return checksum
                    .substring("sha256:"
                            .length());
        }

        /** Pack object key */
        public String objectKey() {

            return "packs/" + packId + "/" + buildId + "/" + hex() + ".pack";
        }

        /** manifest object key */
        public String manifestKey() {

            return "packs/" + packId + "/publications/" + sequence + ".json";
        }

        /** manifest JSON bytes */
        public byte[] manifestBytes() {

            return json(manifest);
        }

        /** 필드 하나를 바꾼 사본 */
        public Published with(
                String field,
                Object value
        ) {

            Map<String, Object> changed = new HashMap<>(manifest);
            changed
                    .put(
                            field,
                            value
                    );

            return new Published(
                    packId,
                    buildId,
                    sequence,
                    pack,
                    checksum,
                    changed
            );
        }
    }

    /** 기본 packId, 발행 번호마다 다른 buildId와 내용 */
    public static Published build(long sequence) {

        return build(
                PACK_ID,
                "spring-boot",
                "4.0.0",
                sequence
        );
    }

    /** packId, 프로젝트, 버전을 지정한 발행 */
    public static Published build(
            String packId,
            String project,
            String version,
            long sequence
    ) {

        String buildId = "00000000-0000-4000-8000-%012d"
                .formatted(sequence);

        try {
            Path work = Files
                    .createTempDirectory("doclens-publication");
            PackWriteResult written = TestPacks
                    .builder()
                    .packId(packId)
                    .project(project)
                    .version(version)
                    .buildId(buildId)
                    .document("overview")
                    .chunk("Spring Boot overview publication " + sequence)
                    .writeTo(work);
            byte[] pack = Files
                    .readAllBytes(written
                            .path());
            Map<String, Object> manifest = new HashMap<>();
            manifest
                    .put(
                            "schemaVersion",
                            1
                    );
            manifest
                    .put(
                            "channelKey",
                            "document:" + project + ":" + version
                    );
            manifest
                    .put(
                            "publicationSequence",
                            sequence
                    );
            manifest
                    .put(
                            "packId",
                            packId
                    );
            manifest
                    .put(
                            "packType",
                            "DOCUMENT"
                    );
            manifest
                    .put(
                            "project",
                            project
                    );
            manifest
                    .put(
                            "exactVersion",
                            version
                    );
            manifest
                    .put(
                            "supportedVersions",
                            List
                                    .of(version)
                    );
            manifest
                    .put(
                            "buildId",
                            buildId
                    );
            manifest
                    .put(
                            "packSchemaVersion",
                            1
                    );
            manifest
                    .put(
                            "checksum",
                            written
                                    .checksum()
                    );
            manifest
                    .put(
                            "sizeBytes",
                            pack.length
                    );
            manifest
                    .put(
                            "embedding",
                            null
                    );
            Published published = new Published(
                    packId,
                    buildId,
                    sequence,
                    pack,
                    written
                            .checksum(),
                    manifest
            );
            manifest
                    .put(
                            "objectKey",
                            published
                                    .objectKey()
                    );

            return published;
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }

    /** 가짜 S3에 manifest와 Pack 올리기 */
    public static void serve(
            FakeS3 s3,
            Published published
    ) {

        s3
                .object(
                        published
                                .manifestKey(),
                        published
                                .manifestBytes()
                );
        s3
                .object(
                        published
                                .objectKey(),
                        published
                                .pack()
                );
    }

    /** 캐시에 Pack 파일만 설치, publication.json은 쓰지 않음, 설치 파일 경로 반환 */
    public static Path installPack(
            Path cacheRoot,
            Published published
    ) {

        try {
            Path file = cacheRoot
                    .resolve(published
                            .objectKey());
            Files
                    .createDirectories(file
                            .getParent());

            return Files
                    .write(
                            file,
                            published
                                    .pack()
                    );
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }

    /** 캐시에 Pack과 manifest 사본 publication.json 설치, 설치 파일 경로 반환 */
    public static Path install(
            Path cacheRoot,
            Published published
    ) {

        Path file = installPack(
                cacheRoot,
                published
        );

        try {
            Files
                    .write(
                            file
                                    .resolveSibling("publication.json"),
                            published
                                    .manifestBytes()
                    );
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }

        return file;
    }

    /** 지도를 JSON bytes로 */
    public static byte[] json(Map<String, Object> value) {

        return JSON
                .writeValueAsBytes(value);
    }
}
