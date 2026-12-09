package io.github.kangwooju.doclens.pipeline.pack.facade;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.convention.TestBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import io.github.kangwooju.doclens.core.embedding.TextEmbedder;
import io.github.kangwooju.doclens.core.embedding.exception.EmbeddingException;
import io.github.kangwooju.doclens.core.embedding.fixture.FakeTextEmbedder;
import io.github.kangwooju.doclens.core.embedding.type.EmbeddingFailure;
import io.github.kangwooju.doclens.core.json.CanonicalJson;
import io.github.kangwooju.doclens.core.pack.dto.PackWriteResult;
import io.github.kangwooju.doclens.core.pack.reader.PackReader;
import io.github.kangwooju.doclens.core.pack.type.DocumentType;
import io.github.kangwooju.doclens.pipeline.embed.repository.ChunkVectorRepository;
import io.github.kangwooju.doclens.pipeline.embed.service.EmbedService;
import io.github.kangwooju.doclens.pipeline.pack.BuildFixtures;
import io.github.kangwooju.doclens.pipeline.pack.dto.BuildRequest;
import io.github.kangwooju.doclens.pipeline.pack.dto.BuildResult;
import io.github.kangwooju.doclens.pipeline.pack.dto.ExportTarget;
import io.github.kangwooju.doclens.pipeline.pack.dto.SourceEntry;
import io.github.kangwooju.doclens.pipeline.pack.exception.BuildNotExportableException;
import io.github.kangwooju.doclens.pipeline.pack.service.BuildService;
import io.github.kangwooju.doclens.pipeline.pack.service.PackExportService;
import io.github.kangwooju.doclens.pipeline.pack.type.BuildStatus;
import io.github.kangwooju.doclens.pipeline.parse.ParseFixtures;
import io.github.kangwooju.doclens.testsupport.PostgresTestConfiguration;

@SpringBootTest(properties = "doclens.pipeline.embedding.enabled=true")
@Import(PostgresTestConfiguration.class)
@DisplayName("임베딩이 켜진 ingest의 EMBED 단계와 벡터 Export")
class EmbedIngestTests {

    private static final String BASE_URL = "https://docs.spring.io/spring-boot/4.1.2/reference/features/";

    @TempDir
    static Path objectRoot;

    @TestBean
    private TextEmbedder textEmbedder;

    @MockitoSpyBean
    private EmbedService embedService;

    @Autowired
    private PackBuildFacade facade;

    @Autowired
    private JdbcClient jdbcClient;

    @Autowired
    private ChunkVectorRepository chunkVectorRepository;

    @Autowired
    private PackExportService packExportService;

    @Autowired
    private BuildService buildService;

    // 가짜 임베딩으로 실제 모델 대체
    static TextEmbedder textEmbedder() {

        return new FakeTextEmbedder();
    }

    // 시험 object root 지정
    @DynamicPropertySource
    static void objectRoot(DynamicPropertyRegistry registry) {

        registry
                .add(
                        "doclens.pipeline.object-root",
                        () -> objectRoot
                                .toString()
                );
    }

    // 시험마다 pipeline 표 비우기와 spy 초기화
    @BeforeEach
    void clean() {

        jdbcClient
                .sql("TRUNCATE pipeline.builds CASCADE")
                .update();
        reset(embedService);
    }

    @Test
    @DisplayName("켜짐 처리 설정 hash는 꺼짐과 다르고 embedding 블록, EMBED 뒤 봉인, 벡터 수는 DONE 청크 수, EMBED 영수증은 벡터 digest")
    void embedsBeforeSealing() throws IOException {

        BuildResult result = facade
                .ingest(request(twoSources()));

        assertNotEquals(
                BuildFixtures
                        .currentHash(),
                facade
                        .processingConfigHash()
        );
        assertTrue(jdbcClient
                .sql("SELECT processing_config_json FROM pipeline.builds")
                .query(String.class)
                .single()
                .contains("\"modelKey\":\"" + FakeTextEmbedder.CONTRACT
                        .modelKey() + "\""));
        assertEquals(
                BuildStatus.SEALED,
                result
                        .status()
        );
        assertEquals(
                count("SELECT count(*) FROM pipeline.document_artifacts a, jsonb_array_elements(CAST(a.pack_document_json AS jsonb) -> 'sections') s, jsonb_array_elements(s -> 'chunks') c"),
                count("SELECT count(*) FROM pipeline.chunk_vectors")
        );
        assertEquals(
                List
                        .of(
                                "CHUNK",
                                "EMBED",
                                "PARSE"
                        ),
                jdbcClient
                        .sql("SELECT stage FROM pipeline.verified_stage_results ORDER BY stage")
                        .query(String.class)
                        .list()
        );
        assertEquals(
                embedService
                        .digest(result
                                .buildId())
                        .digest(),
                receiptDigest()
        );
    }

    @Test
    @DisplayName("보류 문서에는 벡터를 만들지 않음, Build는 NEEDS_REVIEW")
    void skipsHeldDocuments() throws IOException {

        BuildResult result = facade
                .ingest(request(List
                        .of(
                                source(
                                        "reference.html",
                                        BASE_URL + "reference.html"
                                ),
                                source(
                                        "f16-sections-tabs-table-links.html",
                                        "https://docs.spring.io/spring-boot/4.1.2/how-to/f16.html"
                                )
                        )));

        assertEquals(
                BuildStatus.NEEDS_REVIEW,
                result
                        .status()
        );
        assertEquals(
                0,
                count("SELECT count(*) FROM pipeline.chunk_vectors v JOIN pipeline.document_artifacts a USING (build_id, document_id) WHERE a.outcome = 'HELD'")
        );
        assertEquals(
                1,
                count("SELECT count(DISTINCT document_id) FROM pipeline.chunk_vectors")
        );
    }

    @Test
    @DisplayName("EMBED 중간에 멈춘 Build는 재전송 때 벡터 없는 문서만 임베딩, 영수증 digest는 끊김 없는 Build와 같음")
    void resumesFromDocumentsWithoutVectors() throws IOException {

        BuildRequest request = request(twoSources());

        facade
                .ingest(request);

        String uninterrupted = receiptDigest();

        jdbcClient
                .sql("TRUNCATE pipeline.builds CASCADE")
                .update();
        reset(embedService);
        // 첫 문서 저장 뒤 두 번째 문서에서 멈춤
        doCallRealMethod()
                .doThrow(new IllegalStateException("killed"))
                .when(embedService)
                .embed(anyString());

        assertThrows(
                IllegalStateException.class,
                () -> facade
                        .ingest(request)
        );
        assertEquals(
                1,
                count("SELECT count(DISTINCT document_id) FROM pipeline.chunk_vectors")
        );
        assertEquals(
                0,
                count("SELECT count(*) FROM pipeline.verified_stage_results WHERE stage = 'EMBED'")
        );

        reset(embedService);

        BuildResult resumed = facade
                .ingest(request);

        assertEquals(
                BuildStatus.SEALED,
                resumed
                        .status()
        );
        verify(
                embedService,
                times(1)
        )
                .embed(anyString());
        assertEquals(
                uninterrupted,
                receiptDigest()
        );
    }

    @Test
    @DisplayName("영수증을 쓴 뒤 벡터 chunk_id 집합이 DONE 청크와 다르면 Build FAILED")
    void failsOnChunkSetMismatch() throws IOException {

        BuildRequest request = request(twoSources());

        doThrow(new IllegalStateException("killed"))
                .when(embedService)
                .embed(anyString());
        assertThrows(
                IllegalStateException.class,
                () -> facade
                        .ingest(request)
        );
        reset(embedService);

        UUID buildId = jdbcClient
                .sql("SELECT build_id FROM pipeline.builds")
                .query(UUID.class)
                .single();
        String documentId = jdbcClient
                .sql("SELECT min(document_id) FROM pipeline.document_artifacts")
                .query(String.class)
                .single();
        float[] vector = new float[384];
        vector[0] = 1;
        jdbcClient
                .sql("INSERT INTO pipeline.chunk_vectors (build_id, document_id, chunk_id, token_count, embedding) VALUES (?, ?, ?, 3, CAST(CAST(? AS real[]) AS pipeline.vector))")
                .params(
                        buildId,
                        documentId,
                        "sha256:" + "f"
                                .repeat(64),
                        vector
                )
                .update();

        BuildResult result = facade
                .ingest(request);

        assertEquals(
                BuildStatus.FAILED,
                result
                        .status()
        );
        assertTrue(result
                .failureReason()
                .startsWith("chunk vectors differ from DONE chunks: missing "));
        assertTrue(result
                .failureReason()
                .endsWith(", extra 1"));
    }

    @Test
    @DisplayName("추론 실패는 문서 id와 함께 Build FAILED")
    void failsOnEmbeddingError() throws IOException {

        doThrow(new EmbeddingException(
                EmbeddingFailure.INVALID_OUTPUT,
                "non-finite vector"
        ))
                .when(embedService)
                .embed(anyString());

        BuildResult result = facade
                .ingest(request(twoSources()));

        assertEquals(
                BuildStatus.FAILED,
                result
                        .status()
        );
        assertTrue(result
                .failureReason()
                .startsWith("embedding failed for sha256:"));
    }

    @Test
    @DisplayName("임베딩 Build Pack은 PG 벡터를 바이트 그대로 담고 modelKey와 PG token_count로 센 잘린 수, 재반출은 같은 checksum")
    void exportsVectorsIntoPack() throws Exception {

        BuildResult result = facade
                .build(request(twoSources()));
        Path file = objectRoot
                .resolve(result
                        .pack()
                        .objectKey());
        Map<String, String> stored = new HashMap<>();

        chunkVectorRepository
                .stream(
                        result
                                .buildId(),
                        vector -> stored
                                .put(
                                        vector
                                                .chunkId(),
                                        HexFormat
                                                .of()
                                                .formatHex(littleEndian(vector
                                                        .vector()))
                                )
                );

        assertEquals(
                BuildStatus.SUCCEEDED,
                result
                        .status()
        );

        try (PackReader reader = PackReader
                .open(file)) {
            assertEquals(
                    FakeTextEmbedder.CONTRACT
                            .modelKey(),
                    reader
                            .info()
                            .embedding()
                            .modelKey()
            );
            assertEquals(
                    count("SELECT count(*) FROM pipeline.chunk_vectors WHERE token_count > 512"),
                    reader
                            .info()
                            .embedding()
                            .truncatedChunks()
            );
            assertEquals(
                    stored,
                    reader
                            .query(connection -> {
                                Map<String, String> packed = new HashMap<>();

                                try (Statement statement = connection
                                        .createStatement();
                                        ResultSet rows = statement
                                                .executeQuery("SELECT c.chunk_id, hex(v.embedding) FROM chunk_vectors v JOIN chunks c ON c.rowid = v.chunk_rowid")) {
                                    while (rows
                                            .next()) {
                                        packed
                                                .put(
                                                        rows
                                                                .getString(1),
                                                        rows
                                                                .getString(2)
                                                                .toLowerCase(Locale.ROOT)
                                                );
                                    }
                                }

                                return packed;
                            })
            );
        }

        PackWriteResult again = packExportService
                .write(buildService
                        .exportTarget(result
                                .buildId()));

        assertEquals(
                result
                        .pack()
                        .checksum(),
                again
                        .checksum()
        );
        assertEquals(
                result
                        .pack()
                        .logicalContentSha256(),
                again
                        .logicalContentSha256()
        );
        Files
                .delete(again
                        .path());
    }

    @Test
    @DisplayName("처리 설정 modelKey와 다른 모델이 실린 JVM은 임베딩 Build를 반출하지 않음")
    void refusesExportWithAnotherModel() throws IOException {

        BuildResult result = facade
                .ingest(request(twoSources()));
        ExportTarget target = buildService
                .exportTarget(result
                        .buildId());

        assertEquals(
                FakeTextEmbedder.CONTRACT
                        .modelKey(),
                target
                        .embeddingModelKey()
        );
        assertThrows(
                BuildNotExportableException.class,
                () -> packExportService
                        .write(new ExportTarget(
                                target
                                        .build(),
                                target
                                        .sourceSnapshotIds(),
                                target
                                        .chunkReceipt(),
                                "sha256:" + "0"
                                        .repeat(64),
                                target
                                        .embedReceipt(),
                                target
                                        .notices(),
                                target
                                        .legalTexts()
                        ))
        );
    }

    // float32 little-endian bytes
    private static byte[] littleEndian(float[] vector) {

        ByteBuffer buffer = ByteBuffer
                .allocate(vector.length * Float.BYTES)
                .order(ByteOrder.LITTLE_ENDIAN);
        buffer
                .asFloatBuffer()
                .put(vector);

        return buffer
                .array();
    }

    // Reference URL의 fixture 원본 두 개
    private static List<SourceEntry> twoSources() throws IOException {

        return List
                .of(
                        source(
                                "reference.html",
                                BASE_URL + "reference.html"
                        ),
                        source(
                                "f16-sections-tabs-table-links.html",
                                BASE_URL + "f16.html"
                        )
                );
    }

    // 고정 범위 값과 켜짐 처리 설정 hash의 요청
    private BuildRequest request(List<SourceEntry> sources) {

        return new BuildRequest(
                "spring-boot",
                "4.1.2",
                "EXACT_RELEASE",
                "sha256:" + "1"
                        .repeat(64),
                "sha256:" + "2"
                        .repeat(64),
                facade
                        .processingConfigHash(),
                null,
                sources,
                List
                        .of()
        );
    }

    // fixture를 raw 경로에 쓰고 지정 URL로 만든 원본
    private static SourceEntry source(
            String fixture,
            String url
    ) throws IOException {

        byte[] bytes = ParseFixtures
                .html(fixture)
                .getBytes(StandardCharsets.UTF_8);
        String key = "raw/spring-boot/4.1.2/" + fixture;
        Path file = objectRoot
                .resolve(key);

        Files
                .createDirectories(file
                        .getParent());
        Files
                .write(
                        file,
                        bytes
                );

        return new SourceEntry(
                CanonicalJson
                        .sha256(url),
                DocumentType.REFERENCE,
                url,
                url,
                url,
                "snap-1",
                sha256(bytes),
                key
        );
    }

    // EMBED 영수증 digest
    private String receiptDigest() {

        return jdbcClient
                .sql("SELECT output_digest FROM pipeline.verified_stage_results WHERE stage = 'EMBED'")
                .query(String.class)
                .single();
    }

    // 정수 하나를 돌려주는 SQL 결과
    private int count(String sql) {

        return jdbcClient
                .sql(sql)
                .query(Integer.class)
                .single();
    }

    // bytes의 sha256: 접두 hex
    private static String sha256(byte[] bytes) {

        try {
            return "sha256:" + HexFormat
                    .of()
                    .formatHex(MessageDigest
                            .getInstance("SHA-256")
                            .digest(bytes));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }
}
