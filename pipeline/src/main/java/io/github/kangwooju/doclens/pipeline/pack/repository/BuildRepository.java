package io.github.kangwooju.doclens.pipeline.pack.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import io.github.kangwooju.doclens.core.pack.type.DocumentType;
import io.github.kangwooju.doclens.pipeline.pack.dto.ArtifactRow;
import io.github.kangwooju.doclens.pipeline.pack.dto.BuildRow;
import io.github.kangwooju.doclens.pipeline.pack.dto.DocumentHashes;
import io.github.kangwooju.doclens.pipeline.pack.dto.DocumentHold;
import io.github.kangwooju.doclens.pipeline.pack.dto.LegalTexts;
import io.github.kangwooju.doclens.pipeline.pack.dto.NewBuild;
import io.github.kangwooju.doclens.pipeline.pack.dto.PackRecord;
import io.github.kangwooju.doclens.pipeline.pack.dto.SnapshotDiff;
import io.github.kangwooju.doclens.pipeline.pack.dto.SourceEntry;
import io.github.kangwooju.doclens.pipeline.pack.dto.SourceNotice;
import io.github.kangwooju.doclens.pipeline.pack.dto.StageDigest;
import io.github.kangwooju.doclens.pipeline.pack.dto.StoredArtifact;
import io.github.kangwooju.doclens.pipeline.pack.type.ArtifactOutcome;
import io.github.kangwooju.doclens.pipeline.pack.type.BuildStatus;
import io.github.kangwooju.doclens.pipeline.parse.type.HoldReason;
import lombok.RequiredArgsConstructor;

/** pipeline 스키마 SQL, 충돌 무시 INSERT와 상태 CAS로 동시 호출에도 같은 상태에 수렴 */
@Repository
@RequiredArgsConstructor
public class BuildRepository {

    private static final String BUILD_COLUMNS = """
            build_id, job_key, pack_id, source_attribution, created_by, project, exact_version,
            input_snapshot_hash, processing_config_hash, parser_policy_version, chunker_policy_version,
            source_digest, document_count, status, failure_reason,
            pack_object_key, pack_checksum, pack_size_bytes, pack_logical_sha256,
            publication_sequence, published_at
            """;

    // 같은 Pack에서 이 Build보다 낮은 발행 번호 중 가장 높은 Build, 발행 번호는 SUCCEEDED에만 있음
    private static final String PREVIOUS_PUBLISHED = """
            WITH previous AS (
                SELECT p.build_id
                FROM pipeline.builds b
                JOIN pipeline.builds p ON p.pack_id = b.pack_id AND p.publication_sequence < b.publication_sequence
                WHERE b.build_id = ?
                ORDER BY p.publication_sequence DESC
                LIMIT 1
            )
            """;

    // Export cursor가 한 번에 가져오는 문서 수
    private static final int EXPORT_FETCH_SIZE = 16;

    private final JdbcClient jdbcClient;

    /** RUNNING Build 한 행, 같은 작업 키가 이미 있으면 빈 값 */
    public Optional<UUID> insertBuild(NewBuild build) {

        return jdbcClient
                .sql("""
                        INSERT INTO pipeline.builds (
                            build_id, job_key, pack_id, source_attribution, created_by, project, exact_version,
                            applicability, run_input_snapshot_hash, input_scope_key, input_snapshot_hash,
                            processing_config_hash, processing_config_json, parser_policy_version,
                            chunker_policy_version, source_digest, document_count, status)
                        VALUES (
                            :buildId, :jobKey, :packId, :sourceAttribution, :createdBy, :project, :exactVersion,
                            :applicability, :runInputSnapshotHash, :inputScopeKey, :inputSnapshotHash,
                            :processingConfigHash, :processingConfigJson, :parserPolicyVersion,
                            :chunkerPolicyVersion, :sourceDigest, :documentCount, 'RUNNING')
                        ON CONFLICT (job_key) DO NOTHING
                        RETURNING build_id
                        """)
                .paramSource(build)
                .query(UUID.class)
                .optional();
    }

    /** Build의 기대 원본 전체, 열마다 배열 하나로 넘겨 바인드 변수 수 고정 */
    public void insertSources(
            UUID buildId,
            List<SourceEntry> sources
    ) {

        jdbcClient
                .sql("""
                        INSERT INTO pipeline.build_sources (
                            build_id, document_id, document_type, canonical_url, original_url, final_url,
                            source_snapshot_id, raw_sha256, raw_object_key)
                        SELECT :buildId, u.document_id, u.document_type, u.canonical_url, u.original_url,
                            u.final_url, u.source_snapshot_id, u.raw_sha256, u.raw_object_key
                        FROM unnest(
                            CAST(:documentIds AS text[]), CAST(:documentTypes AS text[]),
                            CAST(:canonicalUrls AS text[]), CAST(:originalUrls AS text[]),
                            CAST(:finalUrls AS text[]), CAST(:sourceSnapshotIds AS text[]),
                            CAST(:rawSha256s AS text[]), CAST(:rawObjectKeys AS text[]))
                            AS u(document_id, document_type, canonical_url, original_url, final_url,
                                source_snapshot_id, raw_sha256, raw_object_key)
                        """)
                .param(
                        "buildId",
                        buildId
                )
                .param(
                        "documentIds",
                        column(
                                sources,
                                SourceEntry::documentId
                        )
                )
                .param(
                        "documentTypes",
                        column(
                                sources,
                                source -> source
                                        .documentType()
                                        .name()
                        )
                )
                .param(
                        "canonicalUrls",
                        column(
                                sources,
                                SourceEntry::canonicalUrl
                        )
                )
                .param(
                        "originalUrls",
                        column(
                                sources,
                                SourceEntry::originalUrl
                        )
                )
                .param(
                        "finalUrls",
                        column(
                                sources,
                                SourceEntry::finalUrl
                        )
                )
                .param(
                        "sourceSnapshotIds",
                        column(
                                sources,
                                SourceEntry::sourceSnapshotId
                        )
                )
                .param(
                        "rawSha256s",
                        column(
                                sources,
                                SourceEntry::rawSha256
                        )
                )
                .param(
                        "rawObjectKeys",
                        column(
                                sources,
                                SourceEntry::rawObjectKey
                        )
                )
                .update();
    }

    /** 작업 키의 Build */
    public Optional<BuildRow> findByJobKey(String jobKey) {

        return jdbcClient
                .sql("SELECT " + BUILD_COLUMNS + " FROM pipeline.builds WHERE job_key = ?")
                .param(jobKey)
                .query(BuildRepository::buildRow)
                .optional();
    }

    /** buildId의 Build */
    public Optional<BuildRow> findById(UUID buildId) {

        return jdbcClient
                .sql("SELECT " + BUILD_COLUMNS + " FROM pipeline.builds WHERE build_id = ?")
                .param(buildId)
                .query(BuildRepository::buildRow)
                .optional();
    }

    /** Pack에서 발행 번호가 가장 큰 Build, 발행이 없으면 빈 값 */
    public Optional<BuildRow> findLatestPublished(String packId) {

        return jdbcClient
                .sql("SELECT " + BUILD_COLUMNS + " FROM pipeline.builds WHERE pack_id = ? AND publication_sequence IS NOT NULL ORDER BY publication_sequence DESC LIMIT 1")
                .param(packId)
                .query(BuildRepository::buildRow)
                .optional();
    }

    /** 산출물이 아직 없는 원본, documentId 순 */
    public List<SourceEntry> pendingSources(UUID buildId) {

        return jdbcClient
                .sql("""
                        SELECT s.document_id, s.document_type, s.canonical_url, s.original_url, s.final_url,
                            s.source_snapshot_id, s.raw_sha256, s.raw_object_key
                        FROM pipeline.build_sources s
                        WHERE s.build_id = ?
                            AND NOT EXISTS (
                                SELECT 1 FROM pipeline.document_artifacts a
                                WHERE a.build_id = s.build_id AND a.document_id = s.document_id)
                        ORDER BY s.document_id
                        """)
                .param(buildId)
                .query((rs, row) -> new SourceEntry(
                        rs
                                .getString("document_id"),
                        DocumentType
                                .valueOf(rs
                                        .getString("document_type")),
                        rs
                                .getString("canonical_url"),
                        rs
                                .getString("original_url"),
                        rs
                                .getString("final_url"),
                        rs
                                .getString("source_snapshot_id"),
                        rs
                                .getString("raw_sha256"),
                        rs
                                .getString("raw_object_key")
                ))
                .list();
    }

    /** 보류된 문서와 이유, documentId 순 */
    public List<DocumentHold> holds(UUID buildId) {

        return jdbcClient
                .sql("SELECT document_id, hold_reason FROM pipeline.document_artifacts WHERE build_id = ? AND outcome = 'HELD' ORDER BY document_id")
                .param(buildId)
                .query((rs, row) -> new DocumentHold(
                        rs
                                .getString("document_id"),
                        HoldReason
                                .valueOf(rs
                                        .getString("hold_reason"))
                ))
                .list();
    }

    /** 문서 하나의 산출물, 이미 있으면 false */
    public boolean insertArtifact(
            UUID buildId,
            String documentId,
            ArtifactRow artifact
    ) {

        return jdbcClient
                .sql("""
                        INSERT INTO pipeline.document_artifacts (
                            build_id, document_id, outcome, hold_reason, structured_json, structured_sha256,
                            pack_document_json, pack_document_sha256)
                        VALUES (:buildId, :documentId, :outcome, :holdReason, :structuredJson,
                            :structuredSha256, :packDocumentJson, :packDocumentSha256)
                        ON CONFLICT (build_id, document_id) DO NOTHING
                        """)
                .param(
                        "buildId",
                        buildId
                )
                .param(
                        "documentId",
                        documentId
                )
                .param(
                        "outcome",
                        artifact
                                .outcome()
                                .name()
                )
                .param(
                        "holdReason",
                        artifact
                                .holdReason() == null ? null : artifact
                                        .holdReason()
                                        .name()
                )
                .param(
                        "structuredJson",
                        artifact
                                .structuredJson()
                )
                .param(
                        "structuredSha256",
                        artifact
                                .structuredSha256()
                )
                .param(
                        "packDocumentJson",
                        artifact
                                .packDocumentJson()
                )
                .param(
                        "packDocumentSha256",
                        artifact
                                .packDocumentSha256()
                )
                .update() == 1;
    }

    /** 저장한 산출물의 결과와 hash, JSON 본문은 읽지 않음 */
    public Optional<ArtifactRow> findArtifactHashes(
            UUID buildId,
            String documentId
    ) {

        return jdbcClient
                .sql("SELECT outcome, hold_reason, structured_sha256, pack_document_sha256 FROM pipeline.document_artifacts WHERE build_id = ? AND document_id = ?")
                .params(
                        buildId,
                        documentId
                )
                .query((rs, row) -> new ArtifactRow(
                        ArtifactOutcome
                                .valueOf(rs
                                        .getString("outcome")),
                        rs
                                .getString("hold_reason") == null ? null : HoldReason
                                        .valueOf(rs
                                                .getString("hold_reason")),
                        null,
                        rs
                                .getString("structured_sha256"),
                        null,
                        rs
                                .getString("pack_document_sha256"),
                        List
                                .of()
                ))
                .optional();
    }

    /** 모든 원본에 산출물이 있으면 RUNNING에서 SEALED 또는 NEEDS_REVIEW로, 바뀐 상태 또는 빈 값 */
    public Optional<BuildStatus> seal(UUID buildId) {

        return jdbcClient
                .sql("""
                        UPDATE pipeline.builds b
                        SET status = CASE
                            WHEN EXISTS (
                                SELECT 1 FROM pipeline.document_artifacts a
                                WHERE a.build_id = b.build_id AND a.outcome = 'HELD')
                            THEN 'NEEDS_REVIEW' ELSE 'SEALED' END
                        WHERE b.build_id = ?
                            AND b.status = 'RUNNING'
                            AND NOT EXISTS (
                                SELECT 1 FROM pipeline.build_sources s
                                WHERE s.build_id = b.build_id
                                    AND NOT EXISTS (
                                        SELECT 1 FROM pipeline.document_artifacts a
                                        WHERE a.build_id = s.build_id AND a.document_id = s.document_id))
                        RETURNING b.status
                        """)
                .param(buildId)
                .query((rs, row) -> BuildStatus
                        .valueOf(rs
                                .getString("status")))
                .optional();
    }

    /** DONE 산출물의 hash와 JSON 바이트 수, documentId 순 */
    public List<DocumentHashes> doneHashes(UUID buildId) {

        return jdbcClient
                .sql("""
                        SELECT document_id, structured_sha256, pack_document_sha256,
                            octet_length(structured_json) AS structured_bytes,
                            octet_length(pack_document_json) AS pack_document_bytes
                        FROM pipeline.document_artifacts
                        WHERE build_id = ? AND outcome = 'DONE'
                        ORDER BY document_id
                        """)
                .param(buildId)
                .query((rs, row) -> new DocumentHashes(
                        rs
                                .getString("document_id"),
                        rs
                                .getString("structured_sha256"),
                        rs
                                .getString("pack_document_sha256"),
                        rs
                                .getLong("structured_bytes"),
                        rs
                                .getLong("pack_document_bytes")
                ))
                .list();
    }

    /** 단계 영수증 한 행 */
    public void insertReceipt(
            UUID buildId,
            String stage,
            StageDigest digest
    ) {

        jdbcClient
                .sql("INSERT INTO pipeline.verified_stage_results (build_id, stage, output_digest, item_count, byte_count) VALUES (?, ?, ?, ?, ?)")
                .params(
                        buildId,
                        stage,
                        digest
                                .digest(),
                        digest
                                .itemCount(),
                        digest
                                .byteCount()
                )
                .update();
    }

    /** RUNNING Build를 사유와 함께 FAILED로, 바뀌었으면 true */
    public boolean fail(
            UUID buildId,
            String reason
    ) {

        return jdbcClient
                .sql("UPDATE pipeline.builds SET status = 'FAILED', failure_reason = ? WHERE build_id = ? AND status = 'RUNNING'")
                .params(
                        reason,
                        buildId
                )
                .update() == 1;
    }

    /** 발행 관문 C1이 막은 SEALED Build를 사유와 함께 FAILED로, 바뀌었으면 true */
    public boolean failSealed(
            UUID buildId,
            String reason
    ) {

        return jdbcClient
                .sql("UPDATE pipeline.builds SET status = 'FAILED', failure_reason = ? WHERE build_id = ? AND status = 'SEALED'")
                .params(
                        reason,
                        buildId
                )
                .update() == 1;
    }

    /** 원본 파일의 알림 줄, 같은 Build에 같은 URL이 이미 있으면 그대로 */
    public void insertNotices(
            UUID buildId,
            List<SourceNotice> notices
    ) {

        for (SourceNotice notice : notices) {
            jdbcClient
                    .sql("INSERT INTO pipeline.source_notices (build_id, url, raw_sha256, lines) VALUES (?, ?, ?, CAST(? AS text[])) ON CONFLICT (build_id, url) DO NOTHING")
                    .params(
                            buildId,
                            notice
                                    .url(),
                            notice
                                    .rawSha256(),
                            notice
                                    .lines()
                                    .toArray(String[]::new)
                    )
                    .update();
        }
    }

    /** Build가 읽은 원본의 URL별 알림 줄, 열이 COLLATE "C"라 URL code point 순 */
    public Map<String, List<String>> notices(UUID buildId) {

        Map<String, List<String>> notices = new LinkedHashMap<>();

        jdbcClient
                .sql("SELECT url, lines FROM pipeline.source_notices WHERE build_id = ? ORDER BY url")
                .param(buildId)
                .query(rs -> {
                    notices
                            .put(
                                    rs
                                            .getString("url"),
                                    List
                                            .of((String[]) rs
                                                    .getArray("lines")
                                                    .getArray())
                            );
                });

        return notices;
    }

    /** 처리 설정 preimage pack 블록의 법적 고정 문구, 그 값이 없는 예전 Build면 빈 값 */
    public Optional<LegalTexts> legalTexts(UUID buildId) {

        return jdbcClient
                .sql("""
                        SELECT p ->> 'legalDigest' AS legal_digest, p ->> 'modifications' AS modifications,
                            p ->> 'disclaimer' AS disclaimer
                        FROM (SELECT CAST(processing_config_json AS jsonb) -> 'pack' AS p
                            FROM pipeline.builds WHERE build_id = ?) c
                        WHERE p ->> 'legalDigest' IS NOT NULL
                        """)
                .param(buildId)
                .query((rs, row) -> new LegalTexts(
                        rs
                                .getString("legal_digest"),
                        rs
                                .getString("modifications"),
                        rs
                                .getString("disclaimer")
                ))
                .optional();
    }

    /** Pack 메타의 원본 snapshot 목록, 열이 COLLATE "C"라 code point 순 */
    public List<String> sourceSnapshotIds(UUID buildId) {

        return jdbcClient
                .sql("SELECT DISTINCT source_snapshot_id FROM pipeline.build_sources WHERE build_id = ? ORDER BY source_snapshot_id")
                .param(buildId)
                .query(String.class)
                .list();
    }

    /** 처리 설정 preimage embedding 블록의 modelKey, 임베딩이 꺼진 Build면 빈 값 */
    public Optional<String> embeddingModelKey(UUID buildId) {

        return Optional
                .ofNullable(jdbcClient
                        .sql("SELECT CAST(processing_config_json AS jsonb) -> 'embedding' ->> 'modelKey' FROM pipeline.builds WHERE build_id = ?")
                        .param(buildId)
                        .query((rs, row) -> rs
                                .getString(1))
                        .list()
                        .getFirst());
    }

    /** 같은 Pack 바로 앞 발행 Build와 원본 차이, raw_sha256이 다르면 changed, documentId 순 */
    public SnapshotDiff snapshotDiff(UUID buildId) {

        UUID previousBuildId = jdbcClient
                .sql(PREVIOUS_PUBLISHED + "SELECT build_id FROM previous")
                .param(buildId)
                .query(UUID.class)
                .optional()
                .orElse(null);
        List<String> added = new ArrayList<>();
        List<String> removed = new ArrayList<>();
        List<String> changed = new ArrayList<>();

        jdbcClient
                .sql(PREVIOUS_PUBLISHED + """
                        SELECT CASE
                                   WHEN p.document_id IS NULL THEN 'added'
                                   WHEN n.document_id IS NULL THEN 'removed'
                                   ELSE 'changed'
                               END AS change,
                               coalesce(n.document_id, p.document_id) AS document_id
                        FROM (SELECT document_id, raw_sha256 FROM pipeline.build_sources WHERE build_id = ?) n
                        FULL JOIN (
                            SELECT document_id, raw_sha256 FROM pipeline.build_sources
                            WHERE build_id IN (SELECT build_id FROM previous)
                        ) p ON p.document_id = n.document_id
                        WHERE n.raw_sha256 IS DISTINCT FROM p.raw_sha256
                        ORDER BY document_id
                        """)
                .params(
                        buildId,
                        buildId
                )
                .query(rs -> {
                    String documentId = rs
                            .getString("document_id");

                    switch (rs
                            .getString("change")) {
                        case "added" -> added
                                .add(documentId);
                        case "removed" -> removed
                                .add(documentId);
                        default -> changed
                                .add(documentId);
                    }
                });

        return new SnapshotDiff(
                previousBuildId,
                added,
                removed,
                changed
        );
    }

    /** 단계 영수증, 없으면 빈 값 */
    public Optional<StageDigest> receipt(
            UUID buildId,
            String stage
    ) {

        return jdbcClient
                .sql("SELECT output_digest, item_count, byte_count FROM pipeline.verified_stage_results WHERE build_id = ? AND stage = ?")
                .params(
                        buildId,
                        stage
                )
                .query((rs, row) -> new StageDigest(
                        rs
                                .getString("output_digest"),
                        rs
                                .getInt("item_count"),
                        rs
                                .getLong("byte_count")
                ))
                .optional();
    }

    /** DONE 산출물을 documentId 순 cursor로 하나씩 넘김, 호출자의 트랜잭션 안에서만 흘려 읽음 */
    public void streamArtifacts(
            UUID buildId,
            Consumer<StoredArtifact> consumer
    ) {

        jdbcClient
                .sql("SELECT document_id, pack_document_sha256, pack_document_json FROM pipeline.document_artifacts WHERE build_id = ? AND outcome = 'DONE' ORDER BY document_id")
                .param(buildId)
                .withFetchSize(EXPORT_FETCH_SIZE)
                .query(rs -> {
                    consumer
                            .accept(new StoredArtifact(
                                    rs
                                            .getString("document_id"),
                                    rs
                                            .getString("pack_document_sha256"),
                                    rs
                                            .getString("pack_document_json")
                            ));
                });
    }

    /**
     * SEALED Build를 Pack 기록, 다음 발행 번호와 함께 SUCCEEDED로, 바뀌었으면 true
     * expected가 있으면 Pack의 현재 최대 발행 번호(없으면 0)가 같을 때만, null이면 확인 없이 다음 번호
     * 다른 Build가 같은 번호를 먼저 받으면 unique 제약 위반(DuplicateKeyException)
     */
    public boolean markSucceeded(
            UUID buildId,
            PackRecord pack,
            Long expected
    ) {

        return jdbcClient
                .sql("""
                        UPDATE pipeline.builds b
                        SET status = 'SUCCEEDED',
                            pack_object_key = :objectKey,
                            pack_checksum = :checksum,
                            pack_size_bytes = :sizeBytes,
                            pack_logical_sha256 = :logicalSha256,
                            publication_sequence = (
                                SELECT coalesce(max(x.publication_sequence), 0) + 1
                                FROM pipeline.builds x
                                WHERE x.pack_id = b.pack_id),
                            published_at = clock_timestamp()
                        WHERE b.build_id = :buildId
                            AND b.status = 'SEALED'
                            AND (CAST(:expected AS bigint) IS NULL OR (
                                SELECT coalesce(max(x.publication_sequence), 0)
                                FROM pipeline.builds x
                                WHERE x.pack_id = b.pack_id) = CAST(:expected AS bigint))
                        """)
                .param(
                        "objectKey",
                        pack
                                .objectKey()
                )
                .param(
                        "checksum",
                        pack
                                .checksum()
                )
                .param(
                        "sizeBytes",
                        pack
                                .sizeBytes()
                )
                .param(
                        "logicalSha256",
                        pack
                                .logicalContentSha256()
                )
                .param(
                        "buildId",
                        buildId
                )
                .param(
                        "expected",
                        expected
                )
                .update() == 1;
    }

    // 원본 목록의 열 하나를 배열로
    private static String[] column(
            List<SourceEntry> sources,
            Function<SourceEntry, String> getter
    ) {

        return sources
                .stream()
                .map(getter)
                .toArray(String[]::new);
    }

    // builds 행 하나
    private static BuildRow buildRow(
            ResultSet rs,
            int row
    ) throws SQLException {

        String objectKey = rs
                .getString("pack_object_key");
        OffsetDateTime publishedAt = rs
                .getObject(
                        "published_at",
                        OffsetDateTime.class
                );

        return new BuildRow(
                rs
                        .getObject(
                                "build_id",
                                UUID.class
                        ),
                rs
                        .getString("job_key"),
                rs
                        .getString("pack_id"),
                rs
                        .getString("source_attribution"),
                rs
                        .getString("created_by"),
                rs
                        .getString("project"),
                rs
                        .getString("exact_version"),
                rs
                        .getString("input_snapshot_hash"),
                rs
                        .getString("processing_config_hash"),
                rs
                        .getString("parser_policy_version"),
                rs
                        .getString("chunker_policy_version"),
                rs
                        .getString("source_digest"),
                rs
                        .getInt("document_count"),
                BuildStatus
                        .valueOf(rs
                                .getString("status")),
                rs
                        .getString("failure_reason"),
                objectKey == null ? null : new PackRecord(
                        objectKey,
                        rs
                                .getString("pack_checksum"),
                        rs
                                .getLong("pack_size_bytes"),
                        rs
                                .getString("pack_logical_sha256")
                ),
                rs
                        .getObject(
                                "publication_sequence",
                                Long.class
                        ),
                publishedAt == null ? null : publishedAt
                        .toInstant()
        );
    }
}
