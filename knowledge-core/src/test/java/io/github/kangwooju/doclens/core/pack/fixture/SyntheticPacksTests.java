package io.github.kangwooju.doclens.core.pack.fixture;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;

import io.github.kangwooju.doclens.core.embedding.dto.Embedding;
import io.github.kangwooju.doclens.core.embedding.dto.EmbeddingContract;
import io.github.kangwooju.doclens.core.embedding.fixture.FakeTextEmbedder;
import io.github.kangwooju.doclens.core.json.CanonicalJson;
import io.github.kangwooju.doclens.core.pack.dto.PackChunk;
import io.github.kangwooju.doclens.core.pack.dto.PackDocument;
import io.github.kangwooju.doclens.core.pack.dto.PackInfo;
import io.github.kangwooju.doclens.core.pack.dto.PackSection;
import io.github.kangwooju.doclens.core.pack.exception.PackWriteException;
import io.github.kangwooju.doclens.core.pack.fixture.SyntheticPacks.Build;
import io.github.kangwooju.doclens.core.pack.reader.PackReader;
import io.github.kangwooju.doclens.core.pack.support.LogicalContentHash;
import io.github.kangwooju.doclens.core.pack.type.DocumentType;
import io.github.kangwooju.doclens.core.pack.writer.PackWriter;

@DisplayName("합성 Pack 생성")
class SyntheticPacksTests {

    private static final String UUID_SHAPE = "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}";

    @TempDir
    Path directory;

    @Test
    @DisplayName("크기 축 복제 1은 buildId만 빼고 원본과 표별 행 sha256이 같음")
    void sizeAxisSingleCopyMatchesSource() {

        Path source = source();
        List<Build> builds = SyntheticPacks
                .run(args(
                        source,
                        "size-k1",
                        "size",
                        1
                ));

        assertEquals(
                2,
                builds
                        .size()
        );

        for (Build build : builds) {
            assertEquals(
                    PackRestorer
                            .tableSha256(source),
                    PackRestorer
                            .tableSha256(build
                                    .file())
            );
        }
    }

    @Test
    @DisplayName("크기 축 복제 k는 청크 k배, 벡터 바이트 그대로, 같은 입력이면 같은 논리 hash")
    void sizeAxisCopiesChunksAndVectors() throws Exception {

        Path source = source();
        List<Build> first = SyntheticPacks
                .run(args(
                        source,
                        "size-k3",
                        "size",
                        3
                ));
        List<Build> second = SyntheticPacks
                .run(args(
                        source,
                        "size-k3-again",
                        "size",
                        3
                ));
        Map<String, byte[]> sourceVectors = vectors(source);
        Map<String, byte[]> copiedVectors = vectors(first
                .getFirst()
                .file());

        assertEquals(
                3L * sourceVectors
                        .size(),
                first
                        .getFirst()
                        .chunks()
        );
        assertEquals(
                3 * sourceVectors
                        .size(),
                copiedVectors
                        .size()
        );

        for (Map.Entry<String, byte[]> vector : sourceVectors
                .entrySet()) {
            for (int copy = 0; copy < 3; copy++) {
                assertArrayEquals(
                        vector
                                .getValue(),
                        copiedVectors
                                .get(copy == 0
                                        ? vector
                                                .getKey()
                                        : TestPacks
                                                .id(vector
                                                        .getKey() + ":" + copy))
                );
            }
        }

        assertEquals(
                first
                        .getFirst()
                        .logicalContentSha256(),
                second
                        .getFirst()
                        .logicalContentSha256()
        );

        try (PackReader reader = PackReader
                .open(first
                        .getFirst()
                        .file())) {
            assertEquals(
                    PackRestorer
                            .restore(source)
                            .meta()
                            .packId(),
                    reader
                            .info()
                            .packId()
            );
        }
    }

    @Test
    @DisplayName("개수 축은 버전마다 packId가 다르고 docVersion과 문서 exactVersion이 그 버전")
    void countAxisRewritesVersions() throws Exception {

        Path source = source();
        List<Build> builds = SyntheticPacks
                .run(new String[] {
                        "--source",
                        source
                                .toString(),
                        "--out",
                        directory
                                .resolve("count")
                                .toString(),
                        "--axis",
                        "count",
                        "--copies",
                        "2",
                        "--project",
                        "doclens-synth",
                        "--versions",
                        "0.0.1,0.0.2",
                        "--builds",
                        "1"
                });

        assertEquals(
                List
                        .of(
                                "doclens-synth-0.0.1",
                                "doclens-synth-0.0.2"
                        ),
                builds
                        .stream()
                        .map(Build::packId)
                        .toList()
        );

        for (Build build : builds) {
            String version = build
                    .packId()
                    .substring("doclens-synth-"
                            .length());

            try (PackReader reader = PackReader
                    .open(build
                            .file())) {
                PackInfo info = reader
                        .info();

                assertEquals(
                        "doclens-synth",
                        info
                                .project()
                );
                assertEquals(
                        version,
                        info
                                .docVersion()
                );
                assertEquals(
                        List
                                .of(version),
                        reader
                                .query(connection -> {
                                    try (Statement statement = connection
                                            .createStatement();
                                         ResultSet rows = statement
                                                 .executeQuery("SELECT DISTINCT exact_version FROM documents")) {
                                        rows
                                                .next();

                                        return List
                                                .of(rows
                                                        .getString(1));
                                    }
                                })
                );
            }
        }
    }

    @Test
    @DisplayName("Build는 buildId 규칙의 캐시 배치에 쓰고 b=1이 b=2보다 60초 늦으며 목록 파일을 남김")
    void writesCacheLayoutAndBuildLists() throws Exception {

        Path source = source();
        Path out = directory
                .resolve("layout");
        List<Build> builds = SyntheticPacks
                .run(args(
                        source,
                        "layout",
                        "size",
                        1
                ));
        Build answering = builds
                .get(0);
        Build older = builds
                .get(1);

        for (int build = 1; build <= 2; build++) {
            Build written = builds
                    .get(build - 1);

            assertEquals(
                    SyntheticPacks
                            .buildId(
                                    written
                                            .packId(),
                                    build
                            ),
                    written
                            .buildId()
            );
            assertTrue(written
                    .buildId()
                    .matches(UUID_SHAPE));
            assertEquals(
                    out
                            .resolve("packs")
                            .resolve(written
                                    .packId())
                            .resolve(written
                                    .buildId())
                            .resolve(written
                                    .checksum()
                                    .substring("sha256:"
                                            .length()) + ".pack"),
                    written
                            .file()
            );
        }

        assertEquals(
                TestPacks
                        .id("p9:" + answering
                                .packId() + ":1")
                        .substring(
                                7,
                                15
                        ),
                answering
                        .buildId()
                        .substring(
                                0,
                                8
                        )
        );
        assertEquals(
                60_000L,
                Files
                        .getLastModifiedTime(answering
                                .file())
                        .toMillis() - Files
                                .getLastModifiedTime(older
                                        .file())
                                .toMillis()
        );
        assertEquals(
                answering
                        .buildId() + "," + older
                                .buildId() + "\n",
                Files
                        .readString(out
                                .resolve(SyntheticPacks.BUILDS_FILE))
        );
        assertEquals(
                answering
                        .buildId() + "\n",
                Files
                        .readString(out
                                .resolve(SyntheticPacks.ANSWERING_BUILD_FILE))
        );
    }

    @Test
    @DisplayName("--verify는 원본 왕복만 비교하고 아무것도 쓰지 않음")
    void verifyWritesNothing() throws Exception {

        Path source = source();
        List<Path> before = listing();

        assertEquals(
                List
                        .of(),
                SyntheticPacks
                        .run(new String[] {
                                "--verify",
                                "--source",
                                source
                                        .toString()
                        })
        );
        assertEquals(
                before,
                listing()
        );
    }

    @Test
    @DisplayName("vector_omissions 행이 있는 원본은 거절")
    void refusesSourceWithOmissions() throws Exception {

        Path source = source();

        try (Connection connection = DriverManager
                .getConnection("jdbc:sqlite:" + source);
             Statement statement = connection
                     .createStatement()) {
            statement
                    .execute("DELETE FROM chunk_vectors WHERE chunk_rowid = 1");
            statement
                    .execute("INSERT INTO vector_omissions VALUES(1, 'ATOMIC_BLOCK_OVER_MODEL_LIMIT')");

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

        IllegalStateException exception = assertThrows(
                IllegalStateException.class,
                () -> SyntheticPacks
                        .run(args(
                                source,
                                "omissions",
                                "size",
                                1
                        ))
        );

        assertTrue(exception
                .getMessage()
                .contains("vector_omissions"));
        assertFalse(Files
                .exists(directory
                        .resolve("omissions")));
    }

    @Test
    @DisplayName("틀린 인자는 IllegalArgumentException")
    void refusesBadArguments() {

        Path source = source();

        for (String[] args : List
                .of(
                        new String[] {
                                "--source",
                                source
                                        .toString(),
                                "--out",
                                directory
                                        .toString(),
                                "--axis",
                                "width",
                                "--copies",
                                "1"
                        },
                        new String[] {
                                "--source",
                                source
                                        .toString(),
                                "--out",
                                directory
                                        .toString(),
                                "--axis",
                                "size",
                                "--copies",
                                "0"
                        },
                        new String[] {
                                "--source",
                                source
                                        .toString(),
                                "--out",
                                directory
                                        .toString(),
                                "--axis",
                                "size",
                                "--copies",
                                "1",
                                "--versions",
                                "0.0.1"
                        },
                        new String[] {
                                "--source",
                                source
                                        .toString(),
                                "--out",
                                directory
                                        .toString(),
                                "--axis",
                                "count",
                                "--copies",
                                "1",
                                "--project",
                                "doclens-synth",
                                "--versions",
                                "0.0.1,0.0.1"
                        },
                        new String[] {
                                "--verify",
                                "--source",
                                source
                                        .toString(),
                                "--out",
                                directory
                                        .toString()
                        },
                        new String[] {
                                "--source"
                        },
                        new String[] {
                                "--copy",
                                "1"
                        }
                )) {
            assertThrows(
                    IllegalArgumentException.class,
                    () -> SyntheticPacks
                            .run(args),
                    Arrays
                            .toString(args)
            );
        }
    }

    @Test
    @DisplayName("바이트 상한을 넘는 합성 Pack은 PackWriteException")
    void propagatesByteCap() throws Exception {

        int dimension = 1 << 20;
        float[] vector = new float[dimension];

        Arrays
                .fill(
                        vector,
                        1f / 1024
                );

        EmbeddingContract fake = FakeTextEmbedder.CONTRACT;
        EmbeddingContract wide = new EmbeddingContract(
                fake
                        .model(),
                fake
                        .revision(),
                fake
                        .files(),
                dimension,
                fake
                        .queryPrefix(),
                fake
                        .passagePrefix(),
                fake
                        .pooling(),
                fake
                        .normalization(),
                fake
                        .maxTokens(),
                fake
                        .truncation(),
                fake
                        .inputFormatVersion(),
                vector
        );
        String chunkId = TestPacks
                .id("chunk:wide");
        Path source = directory
                .resolve("wide.pack");

        try (PackWriter writer = PackWriter
                .create(
                        source,
                        PackRestorerTests
                                .meta(),
                        wide
                )) {
            writer
                    .add(new PackDocument(
                            TestPacks
                                    .id("document:wide"),
                            "https://docs.spring.io/spring-boot/wide.html",
                            "Wide",
                            DocumentType.REFERENCE,
                            TestPacks.VERSION,
                            TestPacks
                                    .id("source-snapshot"),
                            TestPacks
                                    .id("raw:wide"),
                            "{}",
                            List
                                    .of(new PackSection(
                                            TestPacks
                                                    .id("section:wide"),
                                            null,
                                            null,
                                            List
                                                    .of("Wide"),
                                            0,
                                            List
                                                    .of(new PackChunk(
                                                            chunkId,
                                                            0,
                                                            "wide vector",
                                                            "Wide",
                                                            "[]",
                                                            "{}",
                                                            List
                                                                    .of(),
                                                            List
                                                                    .of(),
                                                            List
                                                                    .of()
                                                    ))
                                    ))
                    ));
            writer
                    .addVector(
                            chunkId,
                            new Embedding(
                                    vector,
                                    1
                            )
                    );
            writer
                    .finish();
        }

        Path out = directory
                .resolve("over-cap");

        PackWriteException exception = assertThrows(
                PackWriteException.class,
                () -> SyntheticPacks
                        .run(args(
                                source,
                                "over-cap",
                                "size",
                                (int) (PackWriter.MAX_PACK_BYTES / (4L * dimension)) + 2
                        ))
        );

        assertTrue(exception
                .getMessage()
                .startsWith("pack exceeds "));

        try (Stream<Path> files = Files
                .walk(out)) {
            assertEquals(
                    List
                            .of(),
                    files
                            .filter(Files::isRegularFile)
                            .toList()
            );
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "DOCLENS_P9_SOURCE_PACK", matches = ".+")
    @DisplayName("실제 Pack은 왕복 검증을 통과하고 복제 2는 열리며 청크와 벡터가 원본의 2배")
    void copiesSourcePack() {

        Path source = Path
                .of(System
                        .getenv("DOCLENS_P9_SOURCE_PACK"));

        SyntheticPacks
                .run(new String[] {
                        "--verify",
                        "--source",
                        source
                                .toString()
                });

        List<Build> builds = SyntheticPacks
                .run(args(
                        source,
                        "source-k2",
                        "size",
                        2
                ));

        for (Build build : builds) {
            assertEquals(
                    2 * info(source)
                            .chunkCount(),
                    info(build
                            .file())
                            .chunkCount()
            );
            assertEquals(
                    2 * vectors(source)
                            .size(),
                    vectors(build
                            .file())
                            .size()
            );
        }
    }

    // 검증을 통과한 Pack 정보
    private static PackInfo info(Path pack) {

        try (PackReader reader = PackReader
                .open(pack)) {
            return reader
                    .info();
        }
    }

    // 임시 디렉터리에 쓴 fixture 원본 Pack
    private Path source() {

        Path source = directory
                .resolve("source.pack");

        if (!Files
                .exists(source)) {
            PackRestorerTests
                    .write(
                            source,
                            PackRestorerTests
                                    .meta(),
                            PackRestorerTests
                                    .documents()
                    );
        }

        return source;
    }

    // 임시 디렉터리 아래 out 이름으로 쓰는 생성 인자, Build는 기본값 2
    private String[] args(
            Path source,
            String out,
            String axis,
            int copies
    ) {

        return new String[] {
                "--source",
                source
                        .toString(),
                "--out",
                directory
                        .resolve(out)
                        .toString(),
                "--axis",
                axis,
                "--copies",
                Integer
                        .toString(copies)
        };
    }

    // chunkId별 벡터 바이트
    private static Map<String, byte[]> vectors(Path pack) {

        try (PackReader reader = PackReader
                .open(pack)) {
            return reader
                    .query(connection -> {
                        Map<String, byte[]> vectors = new HashMap<>();

                        try (Statement statement = connection
                                .createStatement();
                             ResultSet rows = statement
                                     .executeQuery("SELECT c.chunk_id, v.embedding FROM chunk_vectors v JOIN chunks c ON c.rowid = v.chunk_rowid")) {
                            while (rows
                                    .next()) {
                                vectors
                                        .put(
                                                rows
                                                        .getString(1),
                                                rows
                                                        .getBytes(2)
                                        );
                            }
                        }

                        return vectors;
                    });
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        }
    }

    // 임시 디렉터리 아래 모든 경로(정렬)
    private List<Path> listing() throws Exception {

        try (Stream<Path> paths = Files
                .walk(directory)) {
            return paths
                    .sorted()
                    .toList();
        }
    }
}
