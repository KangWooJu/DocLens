package io.github.kangwooju.doclens.core.pack.reader;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import io.github.kangwooju.doclens.core.embedding.dto.Embedding;
import io.github.kangwooju.doclens.core.embedding.fixture.FakeTextEmbedder;
import io.github.kangwooju.doclens.core.embedding.type.EmbeddingRole;
import io.github.kangwooju.doclens.core.json.CanonicalJson;
import io.github.kangwooju.doclens.core.pack.dto.PackEmbedding;
import io.github.kangwooju.doclens.core.pack.dto.PackInfo;
import io.github.kangwooju.doclens.core.pack.dto.PackVectors;
import io.github.kangwooju.doclens.core.pack.dto.PackWriteResult;
import io.github.kangwooju.doclens.core.pack.exception.PackValidationException;
import io.github.kangwooju.doclens.core.pack.fixture.TestPacks;
import io.github.kangwooju.doclens.core.pack.support.LogicalContentHash;
import io.github.kangwooju.doclens.core.pack.type.DocumentType;
import io.github.kangwooju.doclens.core.pack.type.PackValidationReason;

@DisplayName("벡터 Pack 읽기와 검증")
class PackReaderVectorTests {

    private static final FakeTextEmbedder EMBEDDER = new FakeTextEmbedder();

    @TempDir
    Path directory;

    @Test
    @DisplayName("벡터 Pack 왕복과 embedding 요약, 벡터 한 번에 읽기")
    void readsVectorPack() throws Exception {

        PackWriteResult written = vectorPack()
                .writeTo(directory);

        try (PackReader reader = PackReader
                .open(written
                        .path())) {
            PackInfo info = reader
                    .info();

            assertEquals(
                    new PackEmbedding(
                            FakeTextEmbedder.CONTRACT
                                    .modelKey(),
                            384,
                            "float32-le",
                            1
                    ),
                    info
                            .embedding()
            );
            assertEquals(
                    2,
                    info
                            .minReaderVersion()
            );
            assertEquals(
                    List
                            .of(
                                    "BM25",
                                    "SECTIONS",
                                    "VARIANTS",
                                    "VECTOR"
                            ),
                    info
                            .capabilities()
            );

            PackVectors vectors = reader
                    .vectors();
            List<Embedding> expected = EMBEDDER
                    .embed(
                            List
                                    .of(
                                            "howto/data-access\n\nConfigure a DataSource",
                                            "howto/data-access\n\n" + "long "
                                                    .repeat(120),
                                            "reference/web\n\nSecurityFilterChain bean configuration"
                                    ),
                            EmbeddingRole.PASSAGE
                    );

            assertEquals(
                    3,
                    vectors
                            .size()
            );
            assertArrayEquals(
                    new long[] {
                            1,
                            2,
                            3
                    },
                    vectors
                            .chunkRowids()
            );
            assertArrayEquals(
                    new DocumentType[] {
                            DocumentType.REFERENCE,
                            DocumentType.REFERENCE,
                            DocumentType.REFERENCE
                    },
                    vectors
                            .documentTypes()
            );

            for (int index = 0; index < 3; index++) {
                assertArrayEquals(
                        expected
                                .get(index)
                                .vector(),
                        Arrays
                                .copyOfRange(
                                        vectors
                                                .vectors(),
                                        index * 384,
                                        (index + 1) * 384
                                )
                );
            }
        }
    }

    @Test
    @DisplayName("v0.4.0과 바이트가 같은 BM25 Pack 열기")
    void opensV040Pack() {

        PackWriteResult written = TestPacks
                .builder()
                .document("howto/data-access")
                .chunk(
                        "Configure a DataSource with spring.datasource.url",
                        List
                                .of("spring.datasource.url")
                )
                .chunk("Use @Transactional on the service method")
                .document("reference/web")
                .chunk("SecurityFilterChain bean configuration")
                .writeTo(directory);

        // PackWriterTests.keepsBm25PackBytes가 고정한 v0.4.0 Writer 결과와 같은 파일
        assertEquals(
                "sha256:6d408f392338afca16e305d021182deb9a9b0b3e2d54942215c8ae828cd683ef",
                written
                        .checksum()
        );

        try (PackReader reader = PackReader
                .open(written
                        .path())) {
            assertNull(reader
                    .info()
                    .embedding());
            assertEquals(
                    1,
                    reader
                            .info()
                            .minReaderVersion()
            );
            assertEquals(
                    List
                            .of(
                                    "BM25",
                                    "SECTIONS",
                                    "VARIANTS"
                            ),
                    reader
                            .info()
                            .capabilities()
            );
            assertThrows(
                    IllegalStateException.class,
                    reader::vectors
            );
        }
    }

    @Test
    @DisplayName("벡터 대신 omission이 있는 청크 허용")
    void acceptsOmission() {

        Path pack = tampered(
                "omission",
                true,
                "DELETE FROM chunk_vectors WHERE chunk_rowid = 2",
                "INSERT INTO vector_omissions VALUES(2, 'ATOMIC_BLOCK_OVER_MODEL_LIMIT')"
        );

        try (PackReader reader = PackReader
                .open(pack)) {
            assertEquals(
                    2,
                    reader
                            .vectors()
                            .size()
            );
        } catch (Exception exception) {
            throw new AssertionError(exception);
        }
    }

    @Test
    @DisplayName("벡터 누락과 중복, 계약 불일치, 비정규 벡터, embedding 없는 Pack의 벡터 행 거부")
    void refusesInconsistentVectors() {

        assertReason(
                PackValidationReason.INCONSISTENT_CONTENT,
                tampered(
                        "missing",
                        true,
                        "DELETE FROM chunk_vectors WHERE chunk_rowid = 2"
                )
        );
        assertReason(
                PackValidationReason.INCONSISTENT_CONTENT,
                tampered(
                        "both",
                        true,
                        "INSERT INTO vector_omissions VALUES(2, 'ATOMIC_BLOCK_OVER_MODEL_LIMIT')"
                )
        );
        assertReason(
                PackValidationReason.INCONSISTENT_CONTENT,
                tampered(
                        "model-key",
                        true,
                        "UPDATE chunk_vectors SET model_key = 'sha256:" + "0"
                                .repeat(64) + "' WHERE chunk_rowid = 1"
                )
        );
        assertReason(
                PackValidationReason.INCONSISTENT_CONTENT,
                tampered(
                        "zero-vector",
                        true,
                        "UPDATE chunk_vectors SET embedding = zeroblob(1536) WHERE chunk_rowid = 3"
                )
        );
        assertReason(
                PackValidationReason.INCONSISTENT_CONTENT,
                tampered(
                        "nan",
                        true,
                        "UPDATE chunk_vectors SET embedding = unhex('0000C07F' || substr(hex(embedding), 9)) WHERE chunk_rowid = 1"
                )
        );
        assertReason(
                PackValidationReason.INCONSISTENT_CONTENT,
                tampered(
                        "null-embedding",
                        true,
                        "UPDATE pack_meta SET value = 'null' WHERE key = 'embedding'",
                        "UPDATE pack_meta SET value = '[\"BM25\",\"SECTIONS\",\"VARIANTS\"]' WHERE key = 'capabilities'"
                )
        );
    }

    @Test
    @DisplayName("VECTOR capability와 embedding 불일치, 잘못된 embedding 메타 거부")
    void refusesInvalidEmbeddingMeta() {

        assertReason(
                PackValidationReason.INVALID_META,
                tampered(
                        "no-vector-capability",
                        false,
                        "UPDATE pack_meta SET value = '[\"BM25\",\"SECTIONS\",\"VARIANTS\"]' WHERE key = 'capabilities'"
                )
        );
        assertReason(
                PackValidationReason.INVALID_META,
                tampered(
                        "bad-embedding",
                        false,
                        "UPDATE pack_meta SET value = '{\"modelKey\":\"x\"}' WHERE key = 'embedding'"
                )
        );
    }

    @Test
    @DisplayName("다음 Reader 세대 Pack은 필드 검사 전에 버전 이유로 거부")
    void refusesNextGenerationByVersionFirst() {

        assertReason(
                PackValidationReason.UNSUPPORTED_READER_VERSION,
                tampered(
                        "reader-3",
                        false,
                        "UPDATE pack_meta SET value = '3' WHERE key = 'minReaderVersion'",
                        "UPDATE pack_meta SET value = '[\"BM25\",\"RERANK\"]' WHERE key = 'capabilities'",
                        "UPDATE pack_meta SET value = '{\"kind\":\"future\"}' WHERE key = 'embedding'"
                )
        );
    }

    // 긴 청크 하나가 512 토큰을 넘는 벡터 Pack builder
    private static TestPacks.Builder vectorPack() {

        return TestPacks
                .builder()
                .embedder(EMBEDDER)
                .document("howto/data-access")
                .chunk("Configure a DataSource")
                .chunk("long ".repeat(120))
                .document("reference/web")
                .chunk("SecurityFilterChain bean configuration");
    }

    // 새 벡터 Pack을 SQL로 바꾼 사본, rehash면 논리 해시를 다시 기록해 벡터 검사만 걸리게 함
    private Path tampered(
            String name,
            boolean rehash,
            String... statements
    ) {

        try {
            Path pack = vectorPack()
                    .writeTo(Files
                            .createDirectory(directory
                                    .resolve(name)))
                    .path();

            try (Connection connection = DriverManager
                    .getConnection("jdbc:sqlite:" + pack);
                 Statement statement = connection
                         .createStatement()) {
                for (String sql : statements) {
                    statement
                            .execute(sql);
                }

                if (rehash) {
                    try (PreparedStatement update = connection
                            .prepareStatement("UPDATE pack_meta SET value = ? WHERE key = 'logicalContentSha256'")) {
                        update
                                .setString(
                                        1,
                                        CanonicalJson
                                                .write(LogicalContentHash
                                                        .compute(connection))
                                );
                        update
                                .executeUpdate();
                    }
                }
            }

            return pack;
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        }
    }

    // 열기 거절과 거절 이유 확인
    private static void assertReason(
            PackValidationReason expected,
            Path pack
    ) {

        PackValidationException exception = assertThrows(
                PackValidationException.class,
                () -> PackReader
                        .open(pack)
                        .close()
        );

        assertEquals(
                expected,
                exception
                        .reason(),
                exception
                        .getMessage()
        );
    }
}
