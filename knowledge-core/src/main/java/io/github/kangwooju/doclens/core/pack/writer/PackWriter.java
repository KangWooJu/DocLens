package io.github.kangwooju.doclens.core.pack.writer;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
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
import io.github.kangwooju.doclens.core.pack.exception.PackWriteException;
import io.github.kangwooju.doclens.core.pack.support.LogicalContentHash;
import io.github.kangwooju.doclens.core.pack.support.VectorBlobs;
import io.github.kangwooju.doclens.core.pack.type.PackCapability;
import io.github.kangwooju.doclens.core.pack.type.PackMetaKey;

/**
 * Document Pack v1 Writer
 * 문서는 documentId 순, 섹션과 청크는 ordinal 순으로 받고 순서가 어긋나면 거절
 * embedding 계약을 주면 모든 청크의 벡터를 받아 chunk_vectors에 쓰고 minReaderVersion 2로 기록
 * 파일 검사와 마무리는 PackFileFinalizer 담당
 */
public final class PackWriter implements AutoCloseable {

    /** Pack 파일 상한(512 MiB) */
    public static final long MAX_PACK_BYTES = 536_870_912L;

    private static final String DDL_RESOURCE = "/pack/document-pack-v1.sql";

    private final Path target;
    private final PackMeta meta;
    private final Connection connection;
    private final PreparedStatement insertDocument;
    private final PreparedStatement insertSection;
    private final PreparedStatement insertChunk;
    private final PreparedStatement insertVariant;
    private final PreparedStatement insertIdentifier;
    private final PreparedStatement insertLink;
    private final EmbeddingContract embedding;
    private final String modelKey;
    private final PreparedStatement findChunkRowid;
    private final PreparedStatement insertVector;

    private String lastDocumentId;
    private long nextChunkRowid = 1;
    private long documentCount;
    private long truncatedChunks;
    private boolean finished;

    // 쓰기 연결 준비와 schema 생성
    private PackWriter(
            Path target,
            PackMeta meta,
            EmbeddingContract embedding,
            Connection connection
    ) throws SQLException {

        this.target = target;
        this.meta = meta;
        this.embedding = embedding;
        this.modelKey = embedding == null
                ? null
                : embedding
                        .modelKey();
        this.connection = connection;
        this.insertDocument = connection
                .prepareStatement("INSERT INTO documents VALUES(?,?,?,?,'EXACT_RELEASE',?,?,?,?)");
        this.insertSection = connection
                .prepareStatement("INSERT INTO sections VALUES(?,?,?,?,?,?)");
        this.insertChunk = connection
                .prepareStatement("INSERT INTO chunks VALUES(?,?,?,?,?,?,?,?,?)");
        this.insertVariant = connection
                .prepareStatement("INSERT INTO code_variants VALUES(?,?,?,?,?,?,?,?)");
        this.insertIdentifier = connection
                .prepareStatement("INSERT INTO identifiers VALUES(?,?)");
        this.insertLink = connection
                .prepareStatement("INSERT INTO doc_links VALUES(?,?,?)");
        this.findChunkRowid = connection
                .prepareStatement("SELECT rowid FROM chunks WHERE chunk_id = ?");
        this.insertVector = connection
                .prepareStatement("INSERT INTO chunk_vectors VALUES(?,?,?,?,?)");
    }

    /** 새 벡터 없는 Pack 파일 생성과 Writer 열기, target은 없는 경로만 허용 */
    public static PackWriter create(
            Path target,
            PackMeta meta
    ) {

        return create(
                target,
                meta,
                null
        );
    }

    /** 새 Pack 파일 생성과 Writer 열기, embedding이 null이면 벡터 없는 Pack */
    public static PackWriter create(
            Path target,
            PackMeta meta,
            EmbeddingContract embedding
    ) {

        if (Files
                .exists(target)) {
            throw new PackWriteException("target already exists: " + target);
        }

        Connection connection = null;

        try {
            connection = DriverManager
                    .getConnection("jdbc:sqlite:" + target);

            try (Statement statement = connection
                    .createStatement()) {
                for (String sql : ddlStatements()) {
                    statement
                            .execute(sql);
                }
            }

            connection
                    .setAutoCommit(false);

            return new PackWriter(
                    target,
                    meta,
                    embedding,
                    connection
            );
        } catch (SQLException | IOException exception) {
            closeQuietly(connection);
            deleteQuietly(target);

            throw new PackWriteException(
                    "cannot create pack: " + target,
                    exception
            );
        }
    }

    /** 문서 하나와 섹션, 청크 추가, 거절 시 Writer 종료와 미완성 파일 삭제 */
    public void add(PackDocument document) {

        requireOpen();

        try {
            requireOrderAndVersion(document);
            insertDocument(document);
            insertSections(document);
        } catch (SQLException exception) {
            close();

            throw rejected(
                    "document " + document
                            .documentId(),
                    exception
            );
        } catch (PackWriteException exception) {
            close();

            throw exception;
        }

        lastDocumentId = document
                .documentId();
        documentCount++;
    }

    // 문서 순서(documentId 오름차순)와 문서 버전 일치 검사
    private void requireOrderAndVersion(PackDocument document) {

        if (lastDocumentId != null
                && CanonicalJson
                        .compareCodePoints(
                                lastDocumentId,
                                document
                                        .documentId()
                        ) >= 0) {
            throw new PackWriteException(
                    "documents must be added in ascending documentId order: "
                            + document
                                    .documentId()
                            + " after "
                            + lastDocumentId
            );
        }

        if (!document
                .exactVersion()
                .equals(meta
                        .docVersion())) {
            throw new PackWriteException(
                    "document exactVersion "
                            + document
                                    .exactVersion()
                            + " does not match pack docVersion "
                            + meta
                                    .docVersion()
            );
        }
    }

    /** 이미 추가한 청크 하나의 벡터 저장, 거절 시 Writer 종료와 미완성 파일 삭제 */
    public void addVector(
            String chunkId,
            Embedding vector
    ) {

        requireOpen();

        try {
            if (embedding == null) {
                throw new PackWriteException("writer was created without an embedding contract");
            }

            insertVector(
                    chunkId,
                    vector
            );
        } catch (SQLException exception) {
            close();

            throw rejected(
                    "vector of chunk " + chunkId,
                    exception
            );
        } catch (PackWriteException exception) {
            close();

            throw exception;
        }

        if (vector
                .tokenCount() > embedding
                        .maxTokens()) {
            truncatedChunks++;
        }
    }

    // 청크 rowid 조회, 차원과 단위 벡터 검사 뒤 chunk_vectors 행 저장
    private void insertVector(
            String chunkId,
            Embedding vector
    ) throws SQLException {

        float[] values = vector
                .vector();

        if (values.length != embedding
                .dimension()) {
            throw new PackWriteException(
                    "vector of chunk " + chunkId + " has " + values.length + " values, expected " + embedding
                            .dimension()
            );
        }

        String problem = VectorBlobs
                .problem(
                        values,
                        0,
                        values.length
                );

        if (problem != null) {
            throw new PackWriteException(problem + " in chunk " + chunkId);
        }

        findChunkRowid
                .setString(
                        1,
                        chunkId
                );

        long rowid;

        try (ResultSet rows = findChunkRowid
                .executeQuery()) {
            if (!rows
                    .next()) {
                throw new PackWriteException("vector for unknown chunk " + chunkId);
            }

            rowid = rows
                    .getLong(1);
        }

        insertVector
                .setLong(
                        1,
                        rowid
                );
        insertVector
                .setString(
                        2,
                        modelKey
                );
        insertVector
                .setInt(
                        3,
                        values.length
                );
        insertVector
                .setString(
                        4,
                        VectorBlobs.ENCODING
                );
        insertVector
                .setBytes(
                        5,
                        VectorBlobs
                                .encode(values)
                );
        insertVector
                .executeUpdate();
    }

    /** 메타데이터 쓰기와 파일 완결 */
    public PackWriteResult finish() {

        requireOpen();
        finished = true;

        try {
            requireVectorPerChunk();
            writeMeta();
            String logicalContentSha256 = LogicalContentHash
                    .compute(connection);
            insertMeta(
                    PackMetaKey.LOGICAL_CONTENT_SHA256
                            .key(),
                    CanonicalJson
                            .write(logicalContentSha256)
            );
            connection
                    .commit();
            connection
                    .setAutoCommit(true);

            PackFileFinalizer
                    .verifyDatabase(
                            connection,
                            documentCount,
                            nextChunkRowid - 1
                    );
            closeStatementsAndConnection();

            return PackFileFinalizer
                    .complete(
                            target,
                            logicalContentSha256
                    );
        } catch (SQLException | IOException | UncheckedIOException | PackWriteException exception) {
            closeStatementsAndConnection();
            deleteQuietly(target);

            if (exception instanceof PackWriteException rejected) {
                throw rejected;
            }

            throw new PackWriteException(
                    "cannot finish pack: " + target,
                    exception
            );
        }
    }

    // embedding 계약이 있으면 모든 청크에 벡터와 omission 중 정확히 하나 확인
    private void requireVectorPerChunk() throws SQLException {

        if (embedding == null) {
            return;
        }

        try (Statement statement = connection
                .createStatement();
             ResultSet rows = statement
                     .executeQuery(VectorBlobs.VECTOR_XOR_OMISSION_VIOLATIONS_SQL)) {
            rows
                    .next();

            if (rows
                    .getLong(1) != 0) {
                throw new PackWriteException(
                        rows
                                .getLong(1) + " chunks have no vector or both a vector and an omission"
                );
            }
        }
    }

    /** finish 전 닫기 시 미완성 파일 삭제 */
    @Override
    public void close() {

        if (finished) {
            return;
        }

        finished = true;
        closeStatementsAndConnection();
        deleteQuietly(target);
    }

    // documents 행 저장
    private void insertDocument(PackDocument document) throws SQLException {

        insertDocument
                .setString(
                        1,
                        document
                                .documentId()
                );
        insertDocument
                .setString(
                        2,
                        document
                                .url()
                );
        insertDocument
                .setString(
                        3,
                        document
                                .title()
                );
        insertDocument
                .setString(
                        4,
                        document
                                .documentType()
                                .wireValue()
                );
        insertDocument
                .setString(
                        5,
                        document
                                .exactVersion()
                );
        insertDocument
                .setString(
                        6,
                        document
                                .sourceSnapshotId()
                );
        insertDocument
                .setString(
                        7,
                        document
                                .rawSha256()
                );
        insertDocument
                .setString(
                        8,
                        canonicalJsonColumn(
                                document
                                        .sourceMapJson(),
                                "document sourceMapJson"
                        )
                );
        insertDocument
                .executeUpdate();
    }

    // 섹션 저장, ordinal 순서와 ID 중복, 부모 선언 순서 검사
    private void insertSections(PackDocument document) throws SQLException {

        Set<String> sectionsSoFar = new HashSet<>();
        int previousOrdinal = -1;

        for (PackSection section : document
                .sections()) {
            if (section
                    .ordinal() <= previousOrdinal) {
                throw new PackWriteException(
                        "sections must be in ascending ordinal order in document "
                                + document
                                        .documentId()
                );
            }

            // 부모 섹션은 같은 문서의 앞쪽 섹션만 허용(순환, 다른 문서 참조 차단)
            if (section
                    .parentSectionId() != null
                    && !sectionsSoFar
                            .contains(section
                                    .parentSectionId())) {
                throw new PackWriteException(
                        "parent section "
                                + section
                                        .parentSectionId()
                                + " must be declared earlier in the same document"
                );
            }

            insertSection
                    .setString(
                            1,
                            section
                                    .sectionId()
                    );
            insertSection
                    .setString(
                            2,
                            document
                                    .documentId()
                    );
            insertSection
                    .setString(
                            3,
                            section
                                    .parentSectionId()
                    );
            insertSection
                    .setString(
                            4,
                            section
                                    .anchor()
                    );
            insertSection
                    .setString(
                            5,
                            CanonicalJson
                                    .write(section
                                            .headingPath())
                    );
            insertSection
                    .setInt(
                            6,
                            section
                                    .ordinal()
                    );
            insertSection
                    .executeUpdate();

            insertChunks(
                    document,
                    section
            );

            sectionsSoFar
                    .add(section
                            .sectionId());
            previousOrdinal = section
                    .ordinal();
        }
    }

    // 청크 저장, ordinal 순서 검사와 하위 행 저장
    private void insertChunks(
            PackDocument document,
            PackSection section
    ) throws SQLException {

        int previousOrdinal = -1;

        for (PackChunk chunk : section
                .chunks()) {
            if (chunk
                    .ordinal() <= previousOrdinal) {
                throw new PackWriteException(
                        "chunks must be in ascending ordinal order in section "
                                + section
                                        .sectionId()
                );
            }

            long rowid = nextChunkRowid++;

            insertChunk
                    .setLong(
                            1,
                            rowid
                    );
            insertChunk
                    .setString(
                            2,
                            chunk
                                    .chunkId()
                    );
            insertChunk
                    .setString(
                            3,
                            document
                                    .documentId()
                    );
            insertChunk
                    .setString(
                            4,
                            section
                                    .sectionId()
                    );
            insertChunk
                    .setInt(
                            5,
                            chunk
                                    .ordinal()
                    );
            insertChunk
                    .setString(
                            6,
                            chunk
                                    .content()
                    );
            insertChunk
                    .setString(
                            7,
                            chunk
                                    .headingPath()
                    );
            insertChunk
                    .setString(
                            8,
                            canonicalJsonColumn(
                                    chunk
                                            .blocksJson(),
                                    "chunk blocksJson"
                            )
                    );
            insertChunk
                    .setString(
                            9,
                            canonicalJsonColumn(
                                    chunk
                                            .sourceMapJson(),
                                    "chunk sourceMapJson"
                            )
                    );
            insertChunk
                    .executeUpdate();

            insertVariants(
                    chunk,
                    rowid
            );
            insertIdentifiers(
                    chunk,
                    rowid
            );
            insertLinks(
                    chunk,
                    rowid
            );

            previousOrdinal = chunk
                    .ordinal();
        }
    }

    // 코드 변형 저장, 블록마다 기본 변형 1개 검사
    private void insertVariants(
            PackChunk chunk,
            long rowid
    ) throws SQLException {

        Map<Integer, Integer> defaultsPerBlock = new LinkedHashMap<>();

        for (CodeVariant variant : chunk
                .codeVariants()) {
            defaultsPerBlock
                    .merge(
                            variant
                                    .blockIndex(),
                            variant
                                    .isDefault() ? 1 : 0,
                            Integer::sum
                    );

            insertVariant
                    .setLong(
                            1,
                            rowid
                    );
            insertVariant
                    .setInt(
                            2,
                            variant
                                    .blockIndex()
                    );
            insertVariant
                    .setString(
                            3,
                            variant
                                    .groupType()
                                    .wireValue()
                    );
            insertVariant
                    .setString(
                            4,
                            variant
                                    .variant()
                    );
            insertVariant
                    .setInt(
                            5,
                            variant
                                    .ordinal()
                    );
            insertVariant
                    .setInt(
                            6,
                            variant
                                    .isDefault() ? 1 : 0
                    );
            insertVariant
                    .setString(
                            7,
                            variant
                                    .code()
                    );
            insertVariant
                    .setString(
                            8,
                            canonicalJsonColumn(
                                    variant
                                            .sourceMapJson(),
                                    "variant sourceMapJson"
                            )
                    );
            insertVariant
                    .executeUpdate();
        }

        defaultsPerBlock
                .forEach((blockIndex, defaults) -> {
                    if (defaults != 1) {
                        throw new PackWriteException(
                                "code block "
                                        + blockIndex
                                        + " of chunk "
                                        + chunk
                                                .chunkId()
                                        + " must have exactly one default variant, found "
                                        + defaults
                        );
                    }
                });
    }

    // 청크 식별자 저장
    private void insertIdentifiers(
            PackChunk chunk,
            long rowid
    ) throws SQLException {

        for (String identifier : chunk
                .identifiers()) {
            insertIdentifier
                    .setString(
                            1,
                            identifier
                    );
            insertIdentifier
                    .setLong(
                            2,
                            rowid
                    );
            insertIdentifier
                    .executeUpdate();
        }
    }

    // 청크 문서 링크 저장
    private void insertLinks(
            PackChunk chunk,
            long rowid
    ) throws SQLException {

        for (DocLink link : chunk
                .docLinks()) {
            insertLink
                    .setLong(
                            1,
                            rowid
                    );
            insertLink
                    .setString(
                            2,
                            link
                                    .targetUrl()
                    );
            insertLink
                    .setString(
                            3,
                            link
                                    .targetAnchor()
                    );
            insertLink
                    .executeUpdate();
        }
    }

    // pack_meta 키 저장(logicalContentSha256 제외)
    private void writeMeta() throws SQLException {

        Map<PackMetaKey, Object> values = new EnumMap<>(PackMetaKey.class);
        values
                .put(
                        PackMetaKey.PACK_ID,
                        meta
                                .packId()
                );
        values
                .put(
                        PackMetaKey.PACK_TYPE,
                        "DOCUMENT"
                );
        values
                .put(
                        PackMetaKey.PROJECT,
                        meta
                                .project()
                );
        values
                .put(
                        PackMetaKey.DOC_VERSION,
                        meta
                                .docVersion()
                );
        values
                .put(
                        PackMetaKey.BUILD_ID,
                        meta
                                .buildId()
                );
        values
                .put(
                        PackMetaKey.PACK_SCHEMA_VERSION,
                        1
                );
        values
                .put(
                        PackMetaKey.MIN_READER_VERSION,
                        embedding == null
                                ? 1
                                : 2
                );
        values
                .put(
                        PackMetaKey.INPUT_SNAPSHOT_HASH,
                        meta
                                .inputSnapshotHash()
                );
        values
                .put(
                        PackMetaKey.PROCESSING_CONFIG_HASH,
                        meta
                                .processingConfigHash()
                );
        values
                .put(
                        PackMetaKey.PARSER_POLICY_VERSION,
                        meta
                                .parserPolicyVersion()
                );
        values
                .put(
                        PackMetaKey.CHUNKER_POLICY_VERSION,
                        meta
                                .chunkerPolicyVersion()
                );
        values
                .put(
                        PackMetaKey.SOURCE_ATTRIBUTION,
                        meta
                                .sourceAttribution()
                );
        values
                .put(
                        PackMetaKey.SOURCE_SNAPSHOT_IDS,
                        meta
                                .sourceSnapshotIds()
                );
        values
                .put(
                        PackMetaKey.CAPABILITIES,
                        Stream
                                .of(PackCapability
                                        .values())
                                .filter(capability -> capability != PackCapability.VECTOR
                                        || embedding != null)
                                .map(PackCapability::name)
                                .toList()
                );
        values
                .put(
                        PackMetaKey.EMBEDDING,
                        embeddingMeta()
                );
        values
                .put(
                        PackMetaKey.CREATED_BY,
                        meta
                                .createdBy()
                );

        PackLegal legal = meta
                .legal();

        if (legal != null) {
            values
                    .put(
                            PackMetaKey.SOURCES,
                            legal
                                    .sources()
                    );
            values
                    .put(
                            PackMetaKey.LICENSES,
                            legal
                                    .licenses()
                    );
            values
                    .put(
                            PackMetaKey.LEGAL_DIGEST,
                            legal
                                    .legalDigest()
                    );
            values
                    .put(
                            PackMetaKey.MODIFICATIONS,
                            legal
                                    .modifications()
                    );
            values
                    .put(
                            PackMetaKey.DISCLAIMER,
                            legal
                                    .disclaimer()
                    );
        }

        for (Map.Entry<PackMetaKey, Object> entry : values
                .entrySet()) {
            insertMeta(
                    entry
                            .getKey()
                            .key(),
                    CanonicalJson
                            .write(entry
                                    .getValue())
            );
        }
    }

    // embedding meta 객체(계약 값, modelKey, encoding, truncatedChunks), 런타임 정보 제외, 계약 없으면 null
    private Map<String, Object> embeddingMeta() {

        if (embedding == null) {
            return null;
        }

        return Map
                .ofEntries(
                        Map
                                .entry(
                                        "modelKey",
                                        modelKey
                                ),
                        Map
                                .entry(
                                        "dimension",
                                        embedding
                                                .dimension()
                                ),
                        Map
                                .entry(
                                        "encoding",
                                        VectorBlobs.ENCODING
                                ),
                        Map
                                .entry(
                                        "model",
                                        embedding
                                                .model()
                                ),
                        Map
                                .entry(
                                        "revision",
                                        embedding
                                                .revision()
                                ),
                        Map
                                .entry(
                                        "files",
                                        embedding
                                                .files()
                                ),
                        Map
                                .entry(
                                        "prefixes",
                                        Map
                                                .of(
                                                        "query",
                                                        embedding
                                                                .queryPrefix(),
                                                        "passage",
                                                        embedding
                                                                .passagePrefix()
                                                )
                                ),
                        Map
                                .entry(
                                        "pooling",
                                        embedding
                                                .pooling()
                                ),
                        Map
                                .entry(
                                        "normalization",
                                        embedding
                                                .normalization()
                                ),
                        Map
                                .entry(
                                        "maxTokens",
                                        embedding
                                                .maxTokens()
                                ),
                        Map
                                .entry(
                                        "truncation",
                                        embedding
                                                .truncation()
                                ),
                        Map
                                .entry(
                                        "inputFormatVersion",
                                        embedding
                                                .inputFormatVersion()
                                ),
                        Map
                                .entry(
                                        "truncatedChunks",
                                        truncatedChunks
                                )
                );
    }

    // pack_meta 키 하나의 canonical JSON 값 저장
    private void insertMeta(
            String key,
            String jsonValue
    ) throws SQLException {

        try (PreparedStatement statement = connection
                .prepareStatement("INSERT INTO pack_meta VALUES(?,?)")) {
            statement
                    .setString(
                            1,
                            key
                    );
            statement
                    .setString(
                            2,
                            jsonValue
                    );
            statement
                    .executeUpdate();
        }
    }

    // JSON 컬럼 값의 canonical 변환, 잘못된 JSON 거절
    private static String canonicalJsonColumn(
            String json,
            String name
    ) {

        try {
            return CanonicalJson
                    .canonicalize(json);
        } catch (IllegalArgumentException exception) {
            throw new PackWriteException(
                    name + " is not valid canonical JSON input: " + exception
                            .getMessage(),
                    exception
            );
        }
    }

    // 리소스 DDL 파일의 문장 단위 분리
    private static List<String> ddlStatements() throws IOException {

        try (InputStream in = PackWriter.class
                .getResourceAsStream(DDL_RESOURCE)) {
            if (in == null) {
                throw new IOException("missing resource " + DDL_RESOURCE);
            }

            String ddl = new String(
                    in
                            .readAllBytes(),
                    StandardCharsets.UTF_8
            );

            return Arrays
                    .stream(ddl
                            .split(";\\s*\\n"))
                    .map(String::strip)
                    .filter(sql -> !sql
                            .isEmpty())
                    .toList();
        }
    }

    // SQLite 제약 위반의 PackWriteException 변환
    private PackWriteException rejected(
            String what,
            SQLException exception
    ) {

        return new PackWriteException(
                what + " rejected by pack constraints: " + exception
                        .getMessage(),
                exception
        );
    }

    // finish나 close 뒤 사용 거절
    private void requireOpen() {

        if (finished) {
            throw new PackWriteException("writer is already finished or closed");
        }
    }

    // 준비된 문장과 연결 종료
    private void closeStatementsAndConnection() {

        for (Statement statement : List
                .of(
                        insertDocument,
                        insertSection,
                        insertChunk,
                        insertVariant,
                        insertIdentifier,
                        insertLink,
                        findChunkRowid,
                        insertVector
                )) {
            closeQuietly(statement);
        }

        closeQuietly(connection);
    }

    // 예외 없는 자원 닫기
    private static void closeQuietly(AutoCloseable closeable) {

        if (closeable == null) {
            return;
        }

        try {
            closeable
                    .close();
        } catch (Exception ignored) {
            // 정리 단계의 닫기 실패는 원래 오류를 가리지 않도록 무시
        }
    }

    // 예외 없는 미완성 파일 삭제
    private static void deleteQuietly(Path path) {

        try {
            Files
                    .deleteIfExists(path);

            for (String suffix : PackFileFinalizer.SIDE_FILES) {
                Files
                        .deleteIfExists(path
                                .resolveSibling(path
                                        .getFileName() + suffix));
            }
        } catch (IOException ignored) {
            // 미완성 파일 정리 실패는 원래 오류를 가리지 않도록 무시
        }
    }
}
