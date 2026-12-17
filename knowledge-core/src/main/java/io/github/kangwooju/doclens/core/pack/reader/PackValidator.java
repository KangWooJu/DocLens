package io.github.kangwooju.doclens.core.pack.reader;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import io.github.kangwooju.doclens.core.pack.dto.PackEmbedding;
import io.github.kangwooju.doclens.core.pack.dto.PackInfo;
import io.github.kangwooju.doclens.core.pack.exception.PackValidationException;
import io.github.kangwooju.doclens.core.pack.support.LogicalContentHash;
import io.github.kangwooju.doclens.core.pack.support.VectorBlobs;
import io.github.kangwooju.doclens.core.pack.type.PackCapability;
import io.github.kangwooju.doclens.core.pack.type.PackMetaKey;
import io.github.kangwooju.doclens.core.pack.type.PackValidationReason;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Pack 파일 전체 검증과 PackInfo 생성 */
final class PackValidator {

    private static final long APPLICATION_ID = 1397771083L;
    private static final Pattern FIRST_TOKEN = Pattern
            .compile("[\\p{L}\\p{N}]+");
    private static final Pattern SHA256_ID = Pattern
            .compile("sha256:[0-9a-f]{64}");
    private static final JsonMapper JSON_MAPPER = JsonMapper
            .builder()
            .build();
    // 출처 기록 키, 이전 Pack에는 없어서 선택
    private static final Set<PackMetaKey> OPTIONAL_KEYS = EnumSet
            .of(
                    PackMetaKey.SOURCES,
                    PackMetaKey.LICENSES,
                    PackMetaKey.LEGAL_DIGEST,
                    PackMetaKey.MODIFICATIONS,
                    PackMetaKey.DISCLAIMER
            );

    // 정적 메서드 전용
    private PackValidator() {
    }

    // 검증 순서 실행과 PackInfo 생성, full이 false면 무결성부터 논리 hash까지의 무거운 검사 생략
    static PackInfo validate(
            Connection connection,
            boolean full
    ) throws SQLException {

        try (Statement statement = connection
                .createStatement()) {
            // 버전 검사를 필드 검사보다 먼저 해서 다음 세대 Pack은 필드와 무관하게 버전 이유로 거절
            requireHeader(statement);
            Map<String, JsonNode> meta = readMeta(statement);
            requireVersions(meta);
            PackEmbedding embedding = requireMetaFields(meta);

            if (full) {
                requireIntegrity(statement);
                requireConsistentContent(
                        connection,
                        statement,
                        text(
                                meta,
                                PackMetaKey.DOC_VERSION
                        )
                );
                requireVectors(
                        connection,
                        statement,
                        embedding
                );
                requireSearchIndex(connection);
                requireLogicalHash(
                        connection,
                        text(
                                meta,
                                PackMetaKey.LOGICAL_CONTENT_SHA256
                        )
                );
            }

            return new PackInfo(
                    text(
                            meta,
                            PackMetaKey.PACK_ID
                    ),
                    text(
                            meta,
                            PackMetaKey.PROJECT
                    ),
                    text(
                            meta,
                            PackMetaKey.DOC_VERSION
                    ),
                    text(
                            meta,
                            PackMetaKey.BUILD_ID
                    ),
                    json(
                            meta,
                            PackMetaKey.PACK_SCHEMA_VERSION
                    )
                            .asInt(),
                    json(
                            meta,
                            PackMetaKey.MIN_READER_VERSION
                    )
                            .asInt(),
                    text(
                            meta,
                            PackMetaKey.LOGICAL_CONTENT_SHA256
                    ),
                    json(
                            meta,
                            PackMetaKey.CAPABILITIES
                    )
                            .valueStream()
                            .map(JsonNode::asString)
                            .toList(),
                    count(
                            statement,
                            "SELECT count(*) FROM documents"
                    ),
                    count(
                            statement,
                            "SELECT count(*) FROM chunks"
                    ),
                    embedding
            );
        }
    }

    // application_id, user_version 확인
    private static void requireHeader(Statement statement) throws SQLException {

        long applicationId = count(
                statement,
                "PRAGMA application_id"
        );

        if (applicationId != APPLICATION_ID) {
            throw new PackValidationException(
                    PackValidationReason.NOT_A_PACK,
                    "application_id is " + applicationId + ", expected " + APPLICATION_ID
            );
        }

        long userVersion = count(
                statement,
                "PRAGMA user_version"
        );

        if (userVersion != PackReader.SUPPORTED_SCHEMA_VERSION) {
            throw new PackValidationException(
                    PackValidationReason.UNSUPPORTED_SCHEMA_VERSION,
                    "user_version " + userVersion + " is not supported, expected " + PackReader.SUPPORTED_SCHEMA_VERSION
            );
        }
    }

    // pack_meta JSON 값 읽기
    private static Map<String, JsonNode> readMeta(Statement statement) throws SQLException {

        Map<String, JsonNode> meta = new HashMap<>();

        try (ResultSet rows = statement
                .executeQuery("SELECT key, value FROM pack_meta")) {
            while (rows
                    .next()) {
                try {
                    meta
                            .put(
                                    rows
                                            .getString(1),
                                    JSON_MAPPER
                                            .readTree(rows
                                                    .getString(2))
                            );
                } catch (JacksonException exception) {
                    throw new PackValidationException(
                            PackValidationReason.INVALID_META,
                            "pack_meta " + rows
                                    .getString(1) + " is not JSON",
                            exception
                    );
                }
            }
        }

        return meta;
    }

    // packSchemaVersion, minReaderVersion 지원 범위 확인
    private static void requireVersions(Map<String, JsonNode> meta) {

        JsonNode schemaVersion = required(
                meta,
                PackMetaKey.PACK_SCHEMA_VERSION
        );

        if (!schemaVersion
                .isInt()
                || schemaVersion
                        .asInt() != PackReader.SUPPORTED_SCHEMA_VERSION) {
            throw new PackValidationException(
                    PackValidationReason.UNSUPPORTED_SCHEMA_VERSION,
                    "packSchemaVersion " + schemaVersion + " is not supported, expected " + PackReader.SUPPORTED_SCHEMA_VERSION
            );
        }

        JsonNode minReaderVersion = required(
                meta,
                PackMetaKey.MIN_READER_VERSION
        );

        if (!minReaderVersion
                .isInt()
                || minReaderVersion
                        .asInt() > PackReader.READER_VERSION) {
            throw new PackValidationException(
                    PackValidationReason.UNSUPPORTED_READER_VERSION,
                    "pack requires reader " + minReaderVersion + ", this reader is " + PackReader.READER_VERSION
            );
        }
    }

    // 선택 키를 뺀 필수 키, packType, capabilities, embedding 확인과 embedding 요약 반환(없으면 null)
    private static PackEmbedding requireMetaFields(Map<String, JsonNode> meta) {

        for (PackMetaKey key : PackMetaKey
                .values()) {
            if (!OPTIONAL_KEYS
                    .contains(key)) {
                required(
                        meta,
                        key
                );
            }
        }

        if (!"DOCUMENT"
                .equals(text(
                        meta,
                        PackMetaKey.PACK_TYPE
                ))) {
            throw new PackValidationException(
                    PackValidationReason.INVALID_META,
                    "packType " + text(
                            meta,
                            PackMetaKey.PACK_TYPE
                    ) + " is not supported"
            );
        }

        PackEmbedding embedding = embedding(json(
                meta,
                PackMetaKey.EMBEDDING
        ));
        boolean vectorCapability = false;

        for (JsonNode capability : json(
                meta,
                PackMetaKey.CAPABILITIES
        )
                .values()) {
            if (!isKnownCapability(capability
                    .asString())) {
                throw new PackValidationException(
                        PackValidationReason.INVALID_META,
                        "unknown capability " + capability
                                .asString()
                );
            }

            vectorCapability |= PackCapability.VECTOR
                    .name()
                    .equals(capability
                            .asString());
        }

        if (vectorCapability != (embedding != null)) {
            throw new PackValidationException(
                    PackValidationReason.INVALID_META,
                    "capability VECTOR must be present exactly when embedding is an object"
            );
        }

        return embedding;
    }

    // embedding meta의 요약, null이면 벡터 없는 Pack
    private static PackEmbedding embedding(JsonNode value) {

        if (value
                .isNull()) {
            return null;
        }

        JsonNode modelKey = value
                .path("modelKey");
        JsonNode dimension = value
                .path("dimension");
        JsonNode truncatedChunks = value
                .path("truncatedChunks");

        if (!value
                .isObject()
                || !modelKey
                        .isString()
                || !SHA256_ID
                        .matcher(modelKey
                                .asString())
                        .matches()
                || !dimension
                        .isInt()
                || dimension
                        .asInt() <= 0
                || !VectorBlobs.ENCODING
                        .equals(value
                                .path("encoding")
                                .asString(null))
                || !truncatedChunks
                        .isIntegralNumber()
                || truncatedChunks
                        .asLong() < 0) {
            throw new PackValidationException(
                    PackValidationReason.INVALID_META,
                    "embedding must be null or an object with modelKey, dimension, encoding "
                            + VectorBlobs.ENCODING
                            + " and truncatedChunks"
            );
        }

        return new PackEmbedding(
                modelKey
                        .asString(),
                dimension
                        .asInt(),
                VectorBlobs.ENCODING,
                truncatedChunks
                        .asLong()
        );
    }

    // integrity_check, foreign_key_check 확인
    private static void requireIntegrity(Statement statement) throws SQLException {

        try (ResultSet rows = statement
                .executeQuery("PRAGMA integrity_check")) {
            rows
                    .next();

            if (!"ok"
                    .equals(rows
                            .getString(1))) {
                throw new PackValidationException(
                        PackValidationReason.CORRUPT,
                        "integrity_check: " + rows
                                .getString(1)
                );
            }
        }

        try (ResultSet rows = statement
                .executeQuery("PRAGMA foreign_key_check")) {
            if (rows
                    .next()) {
                throw new PackValidationException(
                        PackValidationReason.CORRUPT,
                        "foreign_key_check failed in table " + rows
                                .getString(1)
                );
            }
        }
    }

    // 청크와 섹션의 문서 일치, 부모 순환, 기본 변형, 버전, 청크 rowid 순서 확인
    private static void requireConsistentContent(
            Connection connection,
            Statement statement,
            String docVersion
    ) throws SQLException {

        requireZero(
                statement,
                "SELECT count(*) FROM chunks c JOIN sections s ON s.section_id = c.section_id "
                        + "WHERE s.document_id <> c.document_id",
                "chunk and its section belong to different documents"
        );
        requireZero(
                statement,
                "SELECT count(*) FROM sections child JOIN sections parent "
                        + "ON parent.section_id = child.parent_section_id "
                        + "WHERE parent.document_id <> child.document_id",
                "parent section belongs to another document"
        );
        requireZero(
                statement,
                "WITH RECURSIVE walk(start, current, depth) AS ("
                        + " SELECT section_id, parent_section_id, 1 FROM sections WHERE parent_section_id IS NOT NULL"
                        + " UNION ALL"
                        + " SELECT walk.start, sections.parent_section_id, walk.depth + 1"
                        + " FROM walk JOIN sections ON sections.section_id = walk.current"
                        + " WHERE sections.parent_section_id IS NOT NULL"
                        + " AND walk.depth <= (SELECT count(*) FROM sections))"
                        + " SELECT count(*) FROM walk WHERE current = start",
                "section parent chain has a cycle"
        );
        requireZero(
                statement,
                "SELECT count(*) FROM (SELECT sum(is_default) AS defaults FROM code_variants "
                        + "GROUP BY chunk_rowid, block_index) WHERE defaults <> 1",
                "code block without exactly one default variant"
        );

        try (PreparedStatement versions = connection
                .prepareStatement("SELECT count(*) FROM documents WHERE applicability <> 'EXACT_RELEASE' OR exact_version <> ?")) {
            versions
                    .setString(
                            1,
                            docVersion
                    );

            try (ResultSet rows = versions
                    .executeQuery()) {
                rows
                        .next();

                if (rows
                        .getLong(1) != 0) {
                    throw new PackValidationException(
                            PackValidationReason.INCONSISTENT_CONTENT,
                            "documents outside exact release " + docVersion
                    );
                }
            }
        }

        requireRowidOrder(statement);
    }

    // 청크 rowid가 1..N 순서인지 확인
    private static void requireRowidOrder(Statement statement) throws SQLException {

        try (ResultSet rows = statement
                .executeQuery(
                        "SELECT c.rowid FROM chunks c JOIN sections s ON s.section_id = c.section_id "
                                + "ORDER BY c.document_id COLLATE BINARY, s.ordinal, c.ordinal, c.chunk_id COLLATE BINARY"
                )) {
            long expected = 1;

            while (rows
                    .next()) {
                if (rows
                        .getLong(1) != expected) {
                    throw new PackValidationException(
                            PackValidationReason.INCONSISTENT_CONTENT,
                            "chunk rowid " + rows
                                    .getLong(1) + " found where " + expected + " was expected"
                    );
                }

                expected++;
            }
        }
    }

    // 벡터 표 확인, 벡터 없는 Pack은 빈 표, 벡터 Pack은 청크마다 벡터 XOR omission과 계약, 길이, 유한값, 단위 norm
    private static void requireVectors(
            Connection connection,
            Statement statement,
            PackEmbedding embedding
    ) throws SQLException {

        if (embedding == null) {
            requireZero(
                    statement,
                    "SELECT (SELECT count(*) FROM chunk_vectors) + (SELECT count(*) FROM vector_omissions)",
                    "vector rows in a pack without embedding"
            );

            return;
        }

        requireZero(
                statement,
                VectorBlobs.VECTOR_XOR_OMISSION_VIOLATIONS_SQL,
                "chunk without exactly one of a vector or an omission"
        );

        try (PreparedStatement mismatched = connection
                .prepareStatement(
                        "SELECT count(*) FROM chunk_vectors WHERE model_key <> ? OR dimension <> ? "
                                + "OR encoding <> ? OR length(embedding) <> 4 * ?"
                )) {
            mismatched
                    .setString(
                            1,
                            embedding
                                    .modelKey()
                    );
            mismatched
                    .setInt(
                            2,
                            embedding
                                    .dimension()
                    );
            mismatched
                    .setString(
                            3,
                            VectorBlobs.ENCODING
                    );
            mismatched
                    .setInt(
                            4,
                            embedding
                                    .dimension()
                    );

            try (ResultSet rows = mismatched
                    .executeQuery()) {
                rows
                        .next();

                if (rows
                        .getLong(1) != 0) {
                    throw new PackValidationException(
                            PackValidationReason.INCONSISTENT_CONTENT,
                            "vectors not matching the embedding meta (" + rows
                                    .getLong(1) + ")"
                    );
                }
            }
        }

        float[] vector = new float[embedding
                .dimension()];

        try (ResultSet rows = statement
                .executeQuery("SELECT chunk_rowid, embedding FROM chunk_vectors")) {
            while (rows
                    .next()) {
                VectorBlobs
                        .decode(
                                rows
                                        .getBytes(2),
                                vector,
                                0
                        );
                String problem = VectorBlobs
                        .problem(
                                vector,
                                0,
                                vector.length
                        );

                if (problem != null) {
                    throw new PackValidationException(
                            PackValidationReason.INCONSISTENT_CONTENT,
                            problem + " in chunk rowid " + rows
                                    .getLong(1)
                    );
                }
            }
        }
    }

    // 표본 MATCH 조회로 검색 색인 확인
    private static void requireSearchIndex(Connection connection) throws SQLException {

        // 앞쪽 청크의 토큰 하나로 실제 MATCH 검색 시 그 청크 조회 여부 확인
        try (PreparedStatement sample = connection
                .prepareStatement("SELECT rowid, content FROM chunks ORDER BY rowid LIMIT 20");
             PreparedStatement match = connection
                     .prepareStatement("SELECT count(*) FROM chunks_fts WHERE chunks_fts MATCH ? AND rowid = ?");
             ResultSet rows = sample
                     .executeQuery()) {

            while (rows
                    .next()) {
                Matcher token = FIRST_TOKEN
                        .matcher(rows
                                .getString(2));

                if (!token
                        .find()) {
                    continue;
                }

                match
                        .setString(
                                1,
                                "\"" + token
                                        .group() + "\""
                        );
                match
                        .setLong(
                                2,
                                rows
                                        .getLong(1)
                        );

                try (ResultSet found = match
                        .executeQuery()) {
                    found
                            .next();

                    if (found
                            .getLong(1) != 1) {
                        throw new PackValidationException(
                                PackValidationReason.SEARCH_INDEX_BROKEN,
                                "chunk " + rows
                                        .getLong(1) + " is not found by its own token"
                        );
                    }
                }

                return;
            }
        }
    }

    // 다시 계산한 논리 해시와 기록 값 일치 확인
    private static void requireLogicalHash(
            Connection connection,
            String recorded
    ) throws SQLException {

        String actual = LogicalContentHash
                .compute(connection);

        if (!actual
                .equals(recorded)) {
            throw new PackValidationException(
                    PackValidationReason.LOGICAL_HASH_MISMATCH,
                    "content hash " + actual + " does not match recorded " + recorded
            );
        }
    }

    // 위반 행 개수 0 확인
    private static void requireZero(
            Statement statement,
            String sql,
            String problem
    ) throws SQLException {

        long found = count(
                statement,
                sql
        );

        if (found != 0) {
            throw new PackValidationException(
                    PackValidationReason.INCONSISTENT_CONTENT,
                    problem + " (" + found + ")"
            );
        }
    }

    // 단일 개수 조회
    private static long count(
            Statement statement,
            String sql
    ) throws SQLException {

        try (ResultSet rows = statement
                .executeQuery(sql)) {
            rows
                    .next();
            return rows
                    .getLong(1);
        }
    }

    // 메타 값의 JSON 문자열 추출
    private static String text(
            Map<String, JsonNode> meta,
            PackMetaKey key
    ) {

        JsonNode value = json(
                meta,
                key
        );

        if (value == null || !value
                .isString()) {
            throw new PackValidationException(
                    PackValidationReason.INVALID_META,
                    "pack_meta " + key
                            .key() + " must be a JSON string"
            );
        }

        return value
                .asString();
    }

    // 메타 키 하나의 JSON 값, 없으면 INVALID_META
    private static JsonNode required(
            Map<String, JsonNode> meta,
            PackMetaKey key
    ) {

        JsonNode value = json(
                meta,
                key
        );

        if (value == null) {
            throw new PackValidationException(
                    PackValidationReason.INVALID_META,
                    "pack_meta is missing " + key
                            .key()
            );
        }

        return value;
    }

    // 메타 키 하나의 JSON 값, 없으면 null
    private static JsonNode json(
            Map<String, JsonNode> meta,
            PackMetaKey key
    ) {

        return meta
                .get(key
                        .key());
    }

    // 알려진 Pack 기능 이름 여부
    private static boolean isKnownCapability(String name) {

        return Stream
                .of(PackCapability
                        .values())
                .anyMatch(capability -> capability
                        .name()
                        .equals(name));
    }
}
