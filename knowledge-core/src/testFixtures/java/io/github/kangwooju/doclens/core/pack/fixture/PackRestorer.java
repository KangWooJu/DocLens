package io.github.kangwooju.doclens.core.pack.fixture;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import io.github.kangwooju.doclens.core.embedding.dto.Embedding;
import io.github.kangwooju.doclens.core.embedding.dto.EmbeddingContract;
import io.github.kangwooju.doclens.core.json.CanonicalJson;
import io.github.kangwooju.doclens.core.pack.dto.CodeVariant;
import io.github.kangwooju.doclens.core.pack.dto.DocLink;
import io.github.kangwooju.doclens.core.pack.dto.PackChunk;
import io.github.kangwooju.doclens.core.pack.dto.PackDocument;
import io.github.kangwooju.doclens.core.pack.dto.PackLegal;
import io.github.kangwooju.doclens.core.pack.dto.PackMeta;
import io.github.kangwooju.doclens.core.pack.dto.PackSection;
import io.github.kangwooju.doclens.core.pack.dto.PackWriteResult;
import io.github.kangwooju.doclens.core.pack.reader.PackReader;
import io.github.kangwooju.doclens.core.pack.support.VectorBlobs;
import io.github.kangwooju.doclens.core.pack.type.DocumentType;
import io.github.kangwooju.doclens.core.pack.type.PackMetaKey;
import io.github.kangwooju.doclens.core.pack.type.VariantGroupType;
import io.github.kangwooju.doclens.core.pack.writer.PackWriter;
import tools.jackson.databind.json.JsonMapper;

/**
 * 시험용 Pack 복원기
 * Pack 파일을 메타, 문서, 벡터, 생략 목록으로 되읽고 PackWriter로 같은 Pack을 다시 쓰기
 * 청크별 토큰 수는 Pack에 없어서 truncatedChunks 수만큼 앞 벡터부터 maxTokens를 넘긴 토큰 수로 재현
 */
public final class PackRestorer {

    private static final JsonMapper JSON_MAPPER = JsonMapper
            .builder()
            .build();

    // 정적 메서드 전용
    private PackRestorer() {
    }

    /** Pack 파일 검증과 복원 */
    public static RestoredPack restore(Path packFile) {

        try (PackReader reader = PackReader
                .open(packFile)) {
            return reader
                    .query(PackRestorer::read);
        } catch (SQLException exception) {
            throw new IllegalStateException(
                    "cannot restore pack " + packFile,
                    exception
            );
        }
    }

    /** 복원한 Pack을 target에 다시 쓰기, 문서는 documentId 순이고 문서마다 그 청크 벡터를 바로 추가 */
    public static PackWriteResult write(
            RestoredPack pack,
            Path target
    ) {

        if (!pack
                .omissions()
                .isEmpty()) {
            throw new IllegalStateException(
                    "PackWriter has no API for vector_omissions, found " + pack
                            .omissions()
                            .size()
            );
        }

        List<PackDocument> documents = pack
                .documents()
                .stream()
                .sorted((left, right) -> CanonicalJson
                        .compareCodePoints(
                                left
                                        .documentId(),
                                right
                                        .documentId()
                        ))
                .toList();
        long truncatedLeft = pack
                .truncatedChunks();

        try (PackWriter writer = PackWriter
                .create(
                        target,
                        pack
                                .meta(),
                        pack
                                .embedding()
                )) {
            for (PackDocument document : documents) {
                writer
                        .add(document);

                if (pack
                        .embedding() == null) {
                    continue;
                }

                for (PackChunk chunk : chunks(document)) {
                    int maxTokens = pack
                            .embedding()
                            .maxTokens();
                    int tokenCount = truncatedLeft > 0
                            ? maxTokens + 1
                            : maxTokens;

                    truncatedLeft--;
                    writer
                            .addVector(
                                    chunk
                                            .chunkId(),
                                    new Embedding(
                                            pack
                                                    .vectors()
                                                    .get(chunk
                                                            .chunkId()),
                                            tokenCount
                                    )
                            );
                }
            }

            return writer
                    .finish();
        }
    }

    /** 표 이름별 행 sha256, 행은 모든 칸 순 정렬, pack_meta buildId 행 제외, FTS 내부 표 포함 */
    public static Map<String, String> tableSha256(Path packFile) {

        try (PackReader reader = PackReader
                .open(packFile)) {
            return reader
                    .query(PackRestorer::tableSha256);
        } catch (SQLException exception) {
            throw new IllegalStateException(
                    "cannot hash tables of pack " + packFile,
                    exception
            );
        }
    }

    // 검증된 연결에서 메타, 문서, 벡터, 생략 목록 읽기
    private static RestoredPack read(Connection connection) throws SQLException {

        Map<String, Object> meta = single(grouped(
                connection,
                "SELECT key, value FROM pack_meta",
                rows -> JSON_MAPPER
                        .readValue(
                                rows
                                        .getString(2),
                                Object.class
                        )
        ));

        Map<String, Object> embedding = value(
                meta,
                PackMetaKey.EMBEDDING
        );

        return new RestoredPack(
                packMeta(meta),
                embedding == null
                        ? null
                        : contract(embedding),
                embedding == null
                        ? 0
                        : ((Number) embedding
                                .get("truncatedChunks"))
                                .longValue(),
                documents(connection),
                single(grouped(
                        connection,
                        "SELECT c.chunk_id, v.embedding FROM chunk_vectors v JOIN chunks c ON c.rowid = v.chunk_rowid",
                        rows -> {
                            byte[] blob = rows
                                    .getBytes(2);
                            float[] vector = new float[blob.length / Float.BYTES];

                            VectorBlobs
                                    .decode(
                                            blob,
                                            vector,
                                            0
                                    );

                            return vector;
                        }
                )),
                single(grouped(
                        connection,
                        "SELECT c.chunk_id, o.reason FROM vector_omissions o JOIN chunks c ON c.rowid = o.chunk_rowid",
                        rows -> rows
                                .getString(2)
                ))
        );
    }

    // pack_meta 값으로 만든 Writer 입력 메타, sources 키가 있으면 출처 기록 포함
    private static PackMeta packMeta(Map<String, Object> meta) {

        PackLegal legal = meta
                .containsKey(PackMetaKey.SOURCES
                        .key())
                        ? new PackLegal(
                                value(
                                        meta,
                                        PackMetaKey.SOURCES
                                ),
                                value(
                                        meta,
                                        PackMetaKey.LICENSES
                                ),
                                value(
                                        meta,
                                        PackMetaKey.LEGAL_DIGEST
                                ),
                                value(
                                        meta,
                                        PackMetaKey.MODIFICATIONS
                                ),
                                value(
                                        meta,
                                        PackMetaKey.DISCLAIMER
                                )
                        )
                        : null;

        return new PackMeta(
                value(
                        meta,
                        PackMetaKey.PACK_ID
                ),
                value(
                        meta,
                        PackMetaKey.PROJECT
                ),
                value(
                        meta,
                        PackMetaKey.DOC_VERSION
                ),
                value(
                        meta,
                        PackMetaKey.BUILD_ID
                ),
                value(
                        meta,
                        PackMetaKey.INPUT_SNAPSHOT_HASH
                ),
                value(
                        meta,
                        PackMetaKey.PROCESSING_CONFIG_HASH
                ),
                value(
                        meta,
                        PackMetaKey.PARSER_POLICY_VERSION
                ),
                value(
                        meta,
                        PackMetaKey.CHUNKER_POLICY_VERSION
                ),
                value(
                        meta,
                        PackMetaKey.SOURCE_ATTRIBUTION
                ),
                value(
                        meta,
                        PackMetaKey.SOURCE_SNAPSHOT_IDS
                ),
                value(
                        meta,
                        PackMetaKey.CREATED_BY
                ),
                legal
        );
    }

    // embedding 메타로 만든 모델 계약, selftest 벡터는 Pack에 없어서 0 벡터
    private static EmbeddingContract contract(Map<String, Object> embedding) {

        Map<String, String> prefixes = cast(embedding
                .get("prefixes"));
        int dimension = cast(embedding
                .get("dimension"));

        return new EmbeddingContract(
                cast(embedding
                        .get("model")),
                cast(embedding
                        .get("revision")),
                cast(embedding
                        .get("files")),
                dimension,
                prefixes
                        .get("query"),
                prefixes
                        .get("passage"),
                cast(embedding
                        .get("pooling")),
                cast(embedding
                        .get("normalization")),
                cast(embedding
                        .get("maxTokens")),
                cast(embedding
                        .get("truncation")),
                cast(embedding
                        .get("inputFormatVersion")),
                new float[dimension]
        );
    }

    // 문서와 섹션, 청크, 코드 변형, 식별자, 문서 링크 복원(documentId 순)
    private static List<PackDocument> documents(Connection connection) throws SQLException {

        Map<String, List<CodeVariant>> variants = grouped(
                connection,
                "SELECT chunk_rowid, block_index, group_type, variant, ordinal, is_default, code, source_map_json "
                        + "FROM code_variants ORDER BY chunk_rowid, block_index, ordinal",
                rows -> new CodeVariant(
                        rows
                                .getInt(2),
                        groupType(rows
                                .getString(3)),
                        rows
                                .getString(4),
                        rows
                                .getInt(5),
                        rows
                                .getInt(6) == 1,
                        rows
                                .getString(7),
                        rows
                                .getString(8)
                )
        );
        Map<String, List<String>> identifiers = grouped(
                connection,
                "SELECT chunk_rowid, identifier FROM identifiers ORDER BY chunk_rowid, identifier",
                rows -> rows
                        .getString(2)
        );
        Map<String, List<DocLink>> links = grouped(
                connection,
                "SELECT from_chunk_rowid, target_url, target_anchor FROM doc_links "
                        + "ORDER BY from_chunk_rowid, target_url, target_anchor",
                rows -> new DocLink(
                        rows
                                .getString(2),
                        rows
                                .getString(3)
                )
        );
        Map<String, List<PackChunk>> chunks = grouped(
                connection,
                "SELECT section_id, rowid, chunk_id, ordinal, content, heading_path, blocks_json, source_map_json "
                        + "FROM chunks ORDER BY section_id, ordinal",
                rows -> new PackChunk(
                        rows
                                .getString(3),
                        rows
                                .getInt(4),
                        rows
                                .getString(5),
                        rows
                                .getString(6),
                        rows
                                .getString(7),
                        rows
                                .getString(8),
                        variants
                                .getOrDefault(
                                        rows
                                                .getString(2),
                                        List
                                                .of()
                                ),
                        identifiers
                                .getOrDefault(
                                        rows
                                                .getString(2),
                                        List
                                                .of()
                                ),
                        links
                                .getOrDefault(
                                        rows
                                                .getString(2),
                                        List
                                                .of()
                                )
                )
        );
        Map<String, List<PackSection>> sections = grouped(
                connection,
                "SELECT document_id, section_id, parent_section_id, anchor, heading_path, ordinal "
                        + "FROM sections ORDER BY document_id, ordinal",
                rows -> new PackSection(
                        rows
                                .getString(2),
                        rows
                                .getString(3),
                        rows
                                .getString(4),
                        cast(JSON_MAPPER
                                .readValue(
                                        rows
                                                .getString(5),
                                        List.class
                                )),
                        rows
                                .getInt(6),
                        chunks
                                .getOrDefault(
                                        rows
                                                .getString(2),
                                        List
                                                .of()
                                )
                )
        );

        return grouped(
                connection,
                "SELECT document_id, url, title, document_type, exact_version, source_snapshot_id, raw_sha256, source_map_json "
                        + "FROM documents ORDER BY document_id",
                rows -> new PackDocument(
                        rows
                                .getString(1),
                        rows
                                .getString(2),
                        rows
                                .getString(3),
                        DocumentType
                                .fromWireValue(rows
                                        .getString(4)),
                        rows
                                .getString(5),
                        rows
                                .getString(6),
                        rows
                                .getString(7),
                        rows
                                .getString(8),
                        sections
                                .getOrDefault(
                                        rows
                                                .getString(1),
                                        List
                                                .of()
                                )
                )
        )
                .values()
                .stream()
                .map(List::getFirst)
                .toList();
    }

    // 표마다 모든 칸 순으로 정렬한 행의 sha256
    private static Map<String, String> tableSha256(Connection connection) throws SQLException {

        Map<String, String> digests = new TreeMap<>();
        List<String> tables = List
                .copyOf(grouped(
                        connection,
                        "SELECT name FROM sqlite_master WHERE type = 'table' AND sql NOT LIKE 'CREATE VIRTUAL%' ORDER BY name",
                        rows -> rows
                                .getString(1)
                )
                        .keySet());

        try (Statement statement = connection
                .createStatement()) {
            for (String table : tables) {
                int columns;

                try (ResultSet rows = statement
                        .executeQuery("SELECT * FROM \"" + table + "\" LIMIT 0")) {
                    columns = rows
                            .getMetaData()
                            .getColumnCount();
                }

                String order = IntStream
                        .rangeClosed(
                                1,
                                columns
                        )
                        .mapToObj(Integer::toString)
                        .collect(Collectors
                                .joining(", "));
                String where = table
                        .equals("pack_meta")
                        ? " WHERE key <> '" + PackMetaKey.BUILD_ID
                                .key() + "'"
                        : "";

                try (ResultSet rows = statement
                        .executeQuery("SELECT * FROM \"" + table + "\"" + where + " ORDER BY " + order)) {
                    digests
                            .put(
                                    table,
                                    sha256(
                                            rows,
                                            columns
                                    )
                            );
                }
            }
        }

        return digests;
    }

    // 행마다 칸 종류 표시와 값을 이어 붙인 sha256(`sha256:` 접두어)
    private static String sha256(
            ResultSet rows,
            int columns
    ) throws SQLException {

        MessageDigest digest;

        try {
            digest = MessageDigest
                    .getInstance("SHA-256");
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }

        while (rows
                .next()) {
            for (int column = 1; column <= columns; column++) {
                Object value = rows
                        .getObject(column);
                String cell = switch (value) {
                    case null -> "n";
                    case byte[] blob -> "b" + HexFormat
                            .of()
                            .formatHex(blob);
                    default -> "v" + value;
                };

                digest
                        .update((cell + "\u0000")
                                .getBytes(StandardCharsets.UTF_8));
            }

            digest
                    .update((byte) '\n');
        }

        return "sha256:" + HexFormat
                .of()
                .formatHex(digest
                        .digest());
    }

    // 문서의 모든 청크(섹션 ordinal, 청크 ordinal 순)
    private static List<PackChunk> chunks(PackDocument document) {

        return document
                .sections()
                .stream()
                .flatMap(section -> section
                        .chunks()
                        .stream())
                .toList();
    }

    // 첫 칸 값별로 묶은 나머지 칸 변환 결과(조회 순서 유지)
    private static <T> Map<String, List<T>> grouped(
            Connection connection,
            String sql,
            Row<T> row
    ) throws SQLException {

        Map<String, List<T>> groups = new LinkedHashMap<>();

        try (Statement statement = connection
                .createStatement();
             ResultSet rows = statement
                     .executeQuery(sql)) {
            while (rows
                    .next()) {
                groups
                        .computeIfAbsent(
                                rows
                                        .getString(1),
                                key -> new ArrayList<>()
                        )
                        .add(row
                                .map(rows));
            }
        }

        return groups;
    }

    // 키마다 값이 하나인 묶음의 단일 값 맵
    private static <T> Map<String, T> single(Map<String, List<T>> groups) {

        Map<String, T> values = new LinkedHashMap<>();

        groups
                .forEach((key, list) -> values
                        .put(
                                key,
                                list
                                        .getFirst()
                        ));

        return values;
    }

    // pack_meta 키의 JSON 값
    private static <T> T value(
            Map<String, Object> meta,
            PackMetaKey key
    ) {

        return cast(meta
                .get(key
                        .key()));
    }

    // JSON에서 읽은 값의 형 변환
    @SuppressWarnings("unchecked")
    private static <T> T cast(Object value) {

        return (T) value;
    }

    // Pack 저장 값의 코드 탭 그룹 종류
    private static VariantGroupType groupType(String wireValue) {

        return Stream
                .of(VariantGroupType
                        .values())
                .filter(type -> type
                        .wireValue()
                        .equals(wireValue))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("unknown variant group type " + wireValue));
    }

    /**
     * 복원한 Pack 내용
     * embedding이 null이면 벡터 없는 Pack, vectors와 omissions의 키는 chunkId
     */
    public record RestoredPack(
            PackMeta meta,
            EmbeddingContract embedding,
            long truncatedChunks,
            List<PackDocument> documents,
            Map<String, float[]> vectors,
            Map<String, String> omissions
    ) {
    }

    // 결과 행 하나의 변환
    @FunctionalInterface
    private interface Row<T> {

        /** 현재 행의 값 */
        T map(ResultSet rows) throws SQLException;
    }
}
