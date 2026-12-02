package io.github.kangwooju.doclens.mcp.update.policy;

import java.util.regex.Pattern;

import org.springframework.stereotype.Component;

import io.github.kangwooju.doclens.mcp.update.dto.PublicationManifest;
import io.github.kangwooju.doclens.mcp.update.dto.S3Reply;
import io.github.kangwooju.doclens.mcp.update.exception.PackUpdateException;
import io.github.kangwooju.doclens.mcp.update.type.ProbeOutcome;
import io.github.kangwooju.doclens.mcp.update.type.UpdateFailure;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * publication manifest 검증과 S3 응답의 없음 판정 규칙
 * 경로를 만들기 전에 packId, buildId, objectKey 모양 확인, I/O 없음
 */
@Component
public class ManifestPolicy {

    /** 계약 schema sizeBytes 상한 */
    public static final long MAX_PACK_BYTES = 536_870_912L;

    private static final Pattern PACK_ID = Pattern
            .compile("[a-z0-9][a-z0-9-]*-[0-9]+\\.[0-9]+\\.[0-9]+(?:\\.RELEASE)?");

    private static final Pattern EXACT_VERSION = Pattern
            .compile("[0-9]+\\.[0-9]+\\.[0-9]+(?:\\.RELEASE)?");

    private static final Pattern BUILD_ID = Pattern
            .compile("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");

    private static final Pattern CHECKSUM = Pattern
            .compile("sha256:[0-9a-f]{64}");

    private static final JsonMapper JSON_MAPPER = JsonMapper
            .builder()
            .build();

    /** packId 모양 검사, 틀리면 INVALID_PACK_ID */
    public void requirePackId(String packId) {

        if (packId == null || !PACK_ID
                .matcher(packId)
                .matches()) {
            throw new PackUpdateException(
                    UpdateFailure.INVALID_PACK_ID,
                    "pack id must look like <project>-<x.y.z>: " + packId
            );
        }
    }

    /** packs/<packId>/publications/<발행 번호>.json object key */
    public String manifestKey(
            String packId,
            long publicationSequence
    ) {

        requirePackId(packId);

        return "packs/" + packId + "/publications/" + publicationSequence + ".json";
    }

    /** S3 응답 판정, AccessDenied는 이번 탐색에서 GET이 한 번 이상 성공한 뒤에만 없음 */
    public ProbeOutcome outcome(
            S3Reply reply,
            boolean succeededBefore
    ) {

        if (reply
                .statusCode() == 200) {
            return ProbeOutcome.FOUND;
        }

        if (reply
                .statusCode() == 404 && "NoSuchKey"
                        .equals(reply
                                .errorCode())) {
            return ProbeOutcome.ABSENT;
        }

        if (succeededBefore && reply
                .statusCode() == 403 && "AccessDenied"
                        .equals(reply
                                .errorCode())) {
            return ProbeOutcome.ABSENT;
        }

        return ProbeOutcome.FAILED;
    }

    /** 요청한 packId와 번호의 manifest bytes 검증, 모르는 필드는 무시, 어긋나면 MANIFEST_INVALID */
    public PublicationManifest manifest(
            byte[] bytes,
            String packId,
            long publicationSequence
    ) {

        requirePackId(packId);

        JsonNode json;

        try {
            json = JSON_MAPPER
                    .readTree(bytes);
        } catch (JacksonException exception) {
            throw invalid(
                    packId,
                    publicationSequence,
                    "unreadable json"
            );
        }

        String buildId = text(
                json,
                "buildId"
        );
        String checksum = text(
                json,
                "checksum"
        );
        String exactVersion = text(
                json,
                "exactVersion"
        );
        JsonNode sizeBytes = json
                .path("sizeBytes");

        require(
                json
                        .path("schemaVersion")
                        .isIntegralNumber()
                        && json
                                .path("schemaVersion")
                                .asLong() == 1,
                packId,
                publicationSequence,
                "schemaVersion"
        );
        require(
                packId
                        .equals(text(
                                json,
                                "packId"
                        )),
                packId,
                publicationSequence,
                "packId"
        );
        require(
                json
                        .path("publicationSequence")
                        .isIntegralNumber()
                        && json
                                .path("publicationSequence")
                                .asLong() == publicationSequence,
                packId,
                publicationSequence,
                "publicationSequence"
        );
        require(
                "DOCUMENT"
                        .equals(text(
                                json,
                                "packType"
                        )),
                packId,
                publicationSequence,
                "packType"
        );
        require(
                json
                        .path("packSchemaVersion")
                        .isIntegralNumber()
                        && json
                                .path("packSchemaVersion")
                                .asLong() == 1,
                packId,
                publicationSequence,
                "packSchemaVersion"
        );
        require(
                json
                        .path("embedding")
                        .isNull(),
                packId,
                publicationSequence,
                "embedding"
        );
        require(
                exactVersion != null && EXACT_VERSION
                        .matcher(exactVersion)
                        .matches()
                        && packId
                                .endsWith("-" + exactVersion),
                packId,
                publicationSequence,
                "exactVersion"
        );
        require(
                buildId != null && BUILD_ID
                        .matcher(buildId)
                        .matches(),
                packId,
                publicationSequence,
                "buildId"
        );
        require(
                checksum != null && CHECKSUM
                        .matcher(checksum)
                        .matches(),
                packId,
                publicationSequence,
                "checksum"
        );
        require(
                sizeBytes
                        .isIntegralNumber()
                        && sizeBytes
                                .canConvertToLong()
                        && sizeBytes
                                .asLong() >= 1
                        && sizeBytes
                                .asLong() <= MAX_PACK_BYTES,
                packId,
                publicationSequence,
                "sizeBytes"
        );

        String objectKey = "packs/" + packId + "/" + buildId + "/" + checksum
                .substring("sha256:"
                        .length()) + ".pack";

        require(
                objectKey
                        .equals(text(
                                json,
                                "objectKey"
                        )),
                packId,
                publicationSequence,
                "objectKey"
        );

        return new PublicationManifest(
                packId,
                publicationSequence,
                buildId,
                objectKey,
                checksum,
                sizeBytes
                        .asLong(),
                bytes
                        .clone()
        );
    }

    // 조건이 거짓이면 어긋난 필드 이름과 함께 MANIFEST_INVALID
    private static void require(
            boolean condition,
            String packId,
            long publicationSequence,
            String field
    ) {

        if (!condition) {
            throw invalid(
                    packId,
                    publicationSequence,
                    field
            );
        }
    }

    // 어긋난 manifest 실패
    private static PackUpdateException invalid(
            String packId,
            long publicationSequence,
            String detail
    ) {

        return new PackUpdateException(
                UpdateFailure.MANIFEST_INVALID,
                packId + " publication " + publicationSequence + ": " + detail
        );
    }

    // 문자열 필드 값, 문자열이 아니면 null
    private static String text(
            JsonNode node,
            String field
    ) {

        JsonNode value = node
                .path(field);

        return value
                .isString()
                ? value
                        .asString()
                : null;
    }
}
