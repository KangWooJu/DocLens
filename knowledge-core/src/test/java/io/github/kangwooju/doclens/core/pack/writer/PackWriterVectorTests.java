package io.github.kangwooju.doclens.core.pack.writer;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import io.github.kangwooju.doclens.core.embedding.dto.Embedding;
import io.github.kangwooju.doclens.core.embedding.fixture.FakeTextEmbedder;
import io.github.kangwooju.doclens.core.embedding.type.EmbeddingRole;
import io.github.kangwooju.doclens.core.json.CanonicalJson;
import io.github.kangwooju.doclens.core.pack.dto.PackChunk;
import io.github.kangwooju.doclens.core.pack.dto.PackDocument;
import io.github.kangwooju.doclens.core.pack.dto.PackWriteResult;
import io.github.kangwooju.doclens.core.pack.exception.PackWriteException;
import io.github.kangwooju.doclens.core.pack.fixture.TestPacks;
import io.github.kangwooju.doclens.core.pack.support.VectorBlobs;
import tools.jackson.databind.json.JsonMapper;

@DisplayName("벡터 Pack 쓰기")
class PackWriterVectorTests {

    private static final FakeTextEmbedder EMBEDDER = new FakeTextEmbedder();

    @TempDir
    Path directory;

    @Test
    @DisplayName("벡터 행, embedding 메타, VECTOR capability, minReaderVersion 2 기록")
    void writesVectorsAndEmbeddingMeta() throws Exception {

        PackWriteResult result = vectorPack(directory)
                .writeTo(directory);

        try (Connection connection = DriverManager
                .getConnection("jdbc:sqlite:" + result
                        .path());
             Statement statement = connection
                     .createStatement()) {
            assertEquals(
                    "[\"BM25\",\"SECTIONS\",\"VARIANTS\",\"VECTOR\"]",
                    meta(
                            statement,
                            "capabilities"
                    )
            );
            assertEquals(
                    "2",
                    meta(
                            statement,
                            "minReaderVersion"
                    )
            );

            String embedding = meta(
                    statement,
                    "embedding"
            );

            assertEquals(
                    CanonicalJson
                            .canonicalize(embedding),
                    embedding
            );
            assertEquals(
                    List
                            .of(
                                    "dimension",
                                    "encoding",
                                    "files",
                                    "inputFormatVersion",
                                    "maxTokens",
                                    "model",
                                    "modelKey",
                                    "normalization",
                                    "pooling",
                                    "prefixes",
                                    "revision",
                                    "truncatedChunks",
                                    "truncation"
                            ),
                    keys(embedding)
            );
            assertEquals(
                    true,
                    embedding
                            .contains("\"modelKey\":\"" + FakeTextEmbedder.CONTRACT
                                    .modelKey() + "\"")
            );
            assertEquals(
                    true,
                    embedding
                            .contains("\"truncatedChunks\":1")
            );

            try (ResultSet rows = statement
                    .executeQuery("SELECT chunk_rowid, model_key, dimension, encoding, embedding FROM chunk_vectors ORDER BY chunk_rowid")) {
                int count = 0;

                while (rows
                        .next()) {
                    count++;
                    assertEquals(
                            FakeTextEmbedder.CONTRACT
                                    .modelKey(),
                            rows
                                    .getString(2)
                    );
                    assertEquals(
                            384,
                            rows
                                    .getInt(3)
                    );
                    assertEquals(
                            VectorBlobs.ENCODING,
                            rows
                                    .getString(4)
                    );
                    assertEquals(
                            1536,
                            rows
                                    .getBytes(5).length
                    );
                }

                assertEquals(
                        3,
                        count
                );
            }
        }
    }

    @Test
    @DisplayName("저장 BLOB의 float32 little-endian 왕복")
    void storesLittleEndianFloats() {

        float[] vector = unit(384);
        float[] decoded = new float[384];

        VectorBlobs
                .decode(
                        VectorBlobs
                                .encode(vector),
                        decoded,
                        0
                );

        assertArrayEquals(
                vector,
                decoded
        );
        assertEquals(
                0,
                VectorBlobs
                        .encode(new float[] {
                                1f
                        })[0]
        );
        assertEquals(
                (byte) 0x3f,
                VectorBlobs
                        .encode(new float[] {
                                1f
                        })[3]
        );
    }

    @Test
    @DisplayName("벡터가 바뀌면 논리 해시도 바뀜")
    void logicalHashCoversVectors() {

        String original = write(
                "original",
                writer -> addAll(
                        writer,
                        0,
                        null
                )
        )
                .logicalContentSha256();
        String changed = write(
                "changed",
                writer -> addAll(
                        writer,
                        0,
                        unit(384)
                )
        )
                .logicalContentSha256();

        assertNotEquals(
                original,
                changed
        );
    }

    @Test
    @DisplayName("누락, 중복, 차원, 비유한값, 비정규 벡터, 모르는 청크, 계약 없는 Writer 거절과 파일 삭제")
    void refusesBadVectors() {

        float[] notFinite = unit(384);
        notFinite[7] = Float.NaN;
        float[] notUnit = unit(384);
        notUnit[0] += 0.5f;

        refused(
                "missing",
                writer -> addAll(
                        writer,
                        1,
                        null
                )
        );
        refused(
                "duplicate",
                writer -> {
                    addAll(
                            writer,
                            0,
                            null
                    );
                    writer
                            .addVector(
                                    chunkIds()
                                            .getFirst(),
                                    new Embedding(
                                            unit(384),
                                            3
                                    )
                            );
                }
        );
        refused(
                "dimension",
                writer -> writer
                        .addVector(
                                chunkIds()
                                        .getFirst(),
                                new Embedding(
                                        unit(383),
                                        3
                                )
                        )
        );
        refused(
                "not-finite",
                writer -> writer
                        .addVector(
                                chunkIds()
                                        .getFirst(),
                                new Embedding(
                                        notFinite,
                                        3
                                )
                        )
        );
        refused(
                "not-unit",
                writer -> writer
                        .addVector(
                                chunkIds()
                                        .getFirst(),
                                new Embedding(
                                        notUnit,
                                        3
                                )
                        )
        );
        refused(
                "unknown-chunk",
                writer -> writer
                        .addVector(
                                TestPacks
                                        .id("no-such-chunk"),
                                new Embedding(
                                        unit(384),
                                        3
                                )
                        )
        );

        Path bm25 = directory
                .resolve("bm25.pack");

        try (PackWriter writer = PackWriter
                .create(
                        bm25,
                        TestPacks
                                .meta("build")
                )) {
            assertThrows(
                    PackWriteException.class,
                    () -> writer
                            .addVector(
                                    chunkIds()
                                            .getFirst(),
                                    new Embedding(
                                            unit(384),
                                            3
                                    )
                            )
            );
        }

        assertFalse(Files
                .exists(bm25));
    }

    // 시험용 벡터 Pack builder, 긴 청크 하나는 512 토큰 초과
    private static TestPacks.Builder vectorPack(Path directory) {

        return TestPacks
                .builder()
                .embedder(EMBEDDER)
                .document("howto/data-access")
                .chunk(
                        "Configure a DataSource with spring.datasource.url",
                        List
                                .of("spring.datasource.url")
                )
                .chunk("long ".repeat(120))
                .document("reference/web")
                .chunk("SecurityFilterChain bean configuration");
    }

    // 벡터 없는 builder 문서로 계약 있는 Writer를 열고 action 실행 뒤 finish
    private PackWriteResult write(
            String name,
            Consumer<PackWriter> action
    ) {

        try (PackWriter writer = PackWriter
                .create(
                        subdirectory(name)
                                .resolve("test.pack"),
                        TestPacks
                                .meta("build"),
                        FakeTextEmbedder.CONTRACT
                )) {
            documents()
                    .forEach(writer::add);
            action
                    .accept(writer);

            return writer
                    .finish();
        }
    }

    // 쓰기 거절과 미완성 파일 삭제 확인
    private void refused(
            String name,
            Consumer<PackWriter> action
    ) {

        Path pack = subdirectory(name)
                .resolve("test.pack");

        assertThrows(
                PackWriteException.class,
                () -> {
                    try (PackWriter writer = PackWriter
                            .create(
                                    pack,
                                    TestPacks
                                            .meta("build"),
                                    FakeTextEmbedder.CONTRACT
                            )) {
                        documents()
                                .forEach(writer::add);
                        action
                                .accept(writer);
                        writer
                                .finish();
                    }
                }
        );
        assertFalse(Files
                .exists(pack));
    }

    // from번째 청크부터 가짜 벡터 저장, first가 있으면 첫 청크만 그 벡터로 대체
    private static void addAll(
            PackWriter writer,
            int from,
            float[] first
    ) {

        List<String> ids = chunkIds();
        List<Embedding> embeddings = embeddings();

        for (int index = from; index < ids
                .size(); index++) {
            writer
                    .addVector(
                            ids
                                    .get(index),
                            index == 0 && first != null
                                    ? new Embedding(
                                            first,
                                            3
                                    )
                                    : embeddings
                                            .get(index)
                    );
        }
    }

    // 벡터 없는 시험 문서 목록
    private static List<PackDocument> documents() {

        return vectorPack(null)
                .embedder(null)
                .documents();
    }

    // 시험 문서의 청크 ID(rowid 순서)
    private static List<String> chunkIds() {

        return documents()
                .stream()
                .flatMap(document -> document
                        .sections()
                        .stream())
                .flatMap(section -> section
                        .chunks()
                        .stream())
                .map(PackChunk::chunkId)
                .toList();
    }

    // 시험 청크의 가짜 임베딩
    private static List<Embedding> embeddings() {

        return EMBEDDER
                .embed(
                        documents()
                                .stream()
                                .flatMap(document -> document
                                        .sections()
                                        .stream())
                                .flatMap(section -> section
                                        .chunks()
                                        .stream())
                                .map(PackChunk::content)
                                .toList(),
                        EmbeddingRole.PASSAGE
                );
    }

    // 첫 원소만 1인 단위 벡터
    private static float[] unit(int dimension) {

        float[] vector = new float[dimension];
        vector[0] = 1f;

        return vector;
    }

    // pack_meta 값 하나
    private static String meta(
            Statement statement,
            String key
    ) throws Exception {

        try (ResultSet rows = statement
                .executeQuery("SELECT value FROM pack_meta WHERE key = '" + key + "'")) {
            rows
                    .next();

            return rows
                    .getString(1);
        }
    }

    // JSON 객체의 최상위 키 목록(canonical 순서)
    private static List<String> keys(String json) {

        return JsonMapper
                .builder()
                .build()
                .readTree(json)
                .properties()
                .stream()
                .map(Map.Entry::getKey)
                .toList();
    }

    // 임시 디렉터리 아래 하위 디렉터리 생성
    private Path subdirectory(String name) {

        try {
            return Files
                    .createDirectory(directory
                            .resolve(name));
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        }
    }
}
