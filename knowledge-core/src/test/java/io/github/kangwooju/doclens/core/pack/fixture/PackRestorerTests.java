package io.github.kangwooju.doclens.core.pack.fixture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;

import io.github.kangwooju.doclens.core.embedding.fixture.FakeTextEmbedder;
import io.github.kangwooju.doclens.core.embedding.type.EmbeddingRole;
import io.github.kangwooju.doclens.core.pack.dto.CodeVariant;
import io.github.kangwooju.doclens.core.pack.dto.DocLink;
import io.github.kangwooju.doclens.core.pack.dto.PackChunk;
import io.github.kangwooju.doclens.core.pack.dto.PackDocument;
import io.github.kangwooju.doclens.core.pack.dto.PackLegal;
import io.github.kangwooju.doclens.core.pack.dto.PackMeta;
import io.github.kangwooju.doclens.core.pack.dto.PackSection;
import io.github.kangwooju.doclens.core.pack.dto.PackWriteResult;
import io.github.kangwooju.doclens.core.pack.fixture.PackRestorer.RestoredPack;
import io.github.kangwooju.doclens.core.pack.reader.PackReader;
import io.github.kangwooju.doclens.core.pack.type.DocumentType;
import io.github.kangwooju.doclens.core.pack.type.VariantGroupType;
import io.github.kangwooju.doclens.core.pack.writer.PackWriter;

@DisplayName("Pack 복원과 다시 쓰기")
class PackRestorerTests {

    private static final FakeTextEmbedder EMBEDDER = new FakeTextEmbedder();

    private static final List<String> QUERIES = List
            .of(
                    "spring",
                    "application",
                    "configuration",
                    "datasource",
                    "lorem"
            );

    @TempDir
    Path directory;

    @Test
    @DisplayName("코드 변형, 식별자, 문서 링크가 있는 Pack을 복원해 다시 쓰면 표별 행 sha256과 FTS 순서가 같음")
    void restoresAndRewritesFixturePack() throws Exception {

        PackMeta meta = meta();
        List<PackDocument> documents = documents();
        PackWriteResult original = write(
                directory
                        .resolve("original.pack"),
                meta,
                documents
        );

        RestoredPack restored = PackRestorer
                .restore(original
                        .path());

        assertEquals(
                meta,
                restored
                        .meta()
        );
        assertEquals(
                documents,
                restored
                        .documents()
        );
        assertEquals(
                1,
                restored
                        .truncatedChunks()
        );
        assertEquals(
                FakeTextEmbedder.CONTRACT
                        .modelKey(),
                restored
                        .embedding()
                        .modelKey()
        );

        assertRoundTrip(
                original
                        .path(),
                restored
        );
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "DOCLENS_P9_SOURCE_PACK", matches = ".+")
    @DisplayName("실제 Pack을 복원해 다시 쓰면 표별 행 sha256과 FTS 순서가 같음")
    void restoresAndRewritesSourcePack() throws Exception {

        Path source = Path
                .of(System
                        .getenv("DOCLENS_P9_SOURCE_PACK"));

        assertRoundTrip(
                source,
                PackRestorer
                        .restore(source)
        );
    }

    // 다시 쓴 Pack과 원본의 표별 행 sha256, 질의별 FTS rowid 순서 비교
    private void assertRoundTrip(
            Path original,
            RestoredPack restored
    ) throws Exception {

        PackWriteResult rewritten = PackRestorer
                .write(
                        restored,
                        directory
                                .resolve("rewritten.pack")
                );
        Map<String, String> originalTables = PackRestorer
                .tableSha256(original);

        assertTrue(originalTables
                .keySet()
                .containsAll(List
                        .of(
                                "pack_meta",
                                "documents",
                                "sections",
                                "chunks",
                                "code_variants",
                                "identifiers",
                                "doc_links",
                                "chunks_fts_data",
                                "chunk_vectors",
                                "vector_omissions"
                        )));
        assertEquals(
                originalTables,
                PackRestorer
                        .tableSha256(rewritten
                                .path())
        );

        for (String query : QUERIES) {
            assertEquals(
                    ftsRowids(
                            original,
                            query
                    ),
                    ftsRowids(
                            rewritten
                                    .path(),
                            query
                    ),
                    query
            );
        }
    }

    // 질의 하나의 chunks_fts rowid 순서(bm25 순)
    private static List<Long> ftsRowids(
            Path pack,
            String query
    ) throws Exception {

        try (PackReader reader = PackReader
                .open(pack)) {
            return reader
                    .query(connection -> {
                        List<Long> rowids = new ArrayList<>();

                        try (PreparedStatement statement = connection
                                .prepareStatement("SELECT rowid FROM chunks_fts WHERE chunks_fts MATCH ? ORDER BY rank, rowid")) {
                            statement
                                    .setString(
                                            1,
                                            query
                                    );

                            try (ResultSet rows = statement
                                    .executeQuery()) {
                                while (rows
                                        .next()) {
                                    rowids
                                            .add(rows
                                                    .getLong(1));
                                }
                            }
                        }

                        return rowids;
                    });
        }
    }

    // 문서를 documentId 순으로 넣고 문서마다 가짜 embedder 벡터를 넣은 fixture Pack
    static PackWriteResult write(
            Path target,
            PackMeta meta,
            List<PackDocument> documents
    ) {

        try (PackWriter writer = PackWriter
                .create(
                        target,
                        meta,
                        EMBEDDER
                                .contract()
                )) {
            for (PackDocument document : documents) {
                writer
                        .add(document);

                for (PackSection section : document
                        .sections()) {
                    for (PackChunk chunk : section
                            .chunks()) {
                        writer
                                .addVector(
                                        chunk
                                                .chunkId(),
                                        EMBEDDER
                                                .embed(
                                                        List
                                                                .of(chunk
                                                                        .headingPath() + "\n\n" + chunk
                                                                                .content()),
                                                        EmbeddingRole.PASSAGE
                                                )
                                                .getFirst()
                                );
                    }
                }
            }

            return writer
                    .finish();
        }
    }

    // 출처 기록이 있는 fixture 메타
    static PackMeta meta() {

        PackMeta meta = TestPacks
                .meta("22222222-2222-4222-8222-222222222222");

        return new PackMeta(
                meta
                        .packId(),
                meta
                        .project(),
                meta
                        .docVersion(),
                meta
                        .buildId(),
                meta
                        .inputSnapshotHash(),
                meta
                        .processingConfigHash(),
                meta
                        .parserPolicyVersion(),
                meta
                        .chunkerPolicyVersion(),
                meta
                        .sourceAttribution(),
                meta
                        .sourceSnapshotIds(),
                meta
                        .createdBy(),
                new PackLegal(
                        List
                                .of(Map
                                        .of(
                                                "project",
                                                TestPacks.PROJECT,
                                                "notices",
                                                List
                                                        .of(
                                                                "NOTICE line",
                                                                "copyright line"
                                                        ),
                                                "pages",
                                                3
                                        )),
                        List
                                .of(Map
                                        .of(
                                                "name",
                                                "Apache-2.0",
                                                "text",
                                                "license text"
                                        )),
                        TestPacks
                                .id("legal-digest"),
                        "modifications text",
                        "disclaimer text"
                )
        );
    }

    // documentId 순 fixture 문서 둘, 첫 문서는 섹션 둘과 코드 변형, 식별자, 문서 링크, 잘린 청크 포함
    static List<PackDocument> documents() {

        String overview = TestPacks
                .id("section:overview");
        String nested = TestPacks
                .id("section:nested");
        PackDocument reference = new PackDocument(
                TestPacks
                        .id("document:reference"),
                "https://docs.spring.io/spring-boot/reference.html",
                "Reference",
                DocumentType.REFERENCE,
                TestPacks.VERSION,
                TestPacks
                        .id("source-snapshot"),
                TestPacks
                        .id("raw:reference"),
                "{\"path\":\"reference.adoc\"}",
                List
                        .of(
                                new PackSection(
                                        overview,
                                        null,
                                        "overview",
                                        List
                                                .of("Overview"),
                                        0,
                                        List
                                                .of(
                                                        new PackChunk(
                                                                TestPacks
                                                                        .id("chunk:overview:0"),
                                                                0,
                                                                "Spring application run with configuration",
                                                                "Overview",
                                                                "[{\"index\":0,\"type\":\"code\"}]",
                                                                "{\"line\":3}",
                                                                List
                                                                        .of(
                                                                                new CodeVariant(
                                                                                        0,
                                                                                        VariantGroupType.LANGUAGE,
                                                                                        "java",
                                                                                        0,
                                                                                        true,
                                                                                        "SpringApplication.run(App.class, args);",
                                                                                        "{\"line\":5}"
                                                                                ),
                                                                                new CodeVariant(
                                                                                        0,
                                                                                        VariantGroupType.LANGUAGE,
                                                                                        "kotlin",
                                                                                        1,
                                                                                        false,
                                                                                        "runApplication<App>(*args)",
                                                                                        "{\"line\":9}"
                                                                                ),
                                                                                new CodeVariant(
                                                                                        1,
                                                                                        VariantGroupType.BUILD_TOOL,
                                                                                        "maven",
                                                                                        0,
                                                                                        true,
                                                                                        "<dependency/>",
                                                                                        "{\"line\":12}"
                                                                                )
                                                                        ),
                                                                List
                                                                        .of(
                                                                                "SpringApplication",
                                                                                "run"
                                                                        ),
                                                                List
                                                                        .of(
                                                                                new DocLink(
                                                                                        "https://docs.spring.io/spring-boot/features.html",
                                                                                        "external-config"
                                                                                ),
                                                                                new DocLink(
                                                                                        "https://docs.spring.io/spring-boot/index.html",
                                                                                        ""
                                                                                )
                                                                        )
                                                        ),
                                                        new PackChunk(
                                                                TestPacks
                                                                        .id("chunk:overview:1"),
                                                                1,
                                                                "lorem spring ".repeat(60),
                                                                "Overview",
                                                                "[]",
                                                                "{}",
                                                                List
                                                                        .of(),
                                                                List
                                                                        .of(),
                                                                List
                                                                        .of()
                                                        )
                                                )
                                ),
                                new PackSection(
                                        nested,
                                        overview,
                                        null,
                                        List
                                                .of(
                                                        "Overview",
                                                        "DataSource"
                                                ),
                                        1,
                                        List
                                                .of(new PackChunk(
                                                        TestPacks
                                                                .id("chunk:nested:0"),
                                                        0,
                                                        "DataSource configuration properties",
                                                        "Overview > DataSource",
                                                        "[]",
                                                        "{}",
                                                        List
                                                                .of(),
                                                        List
                                                                .of("spring.datasource.url"),
                                                        List
                                                                .of(new DocLink(
                                                                        "https://docs.spring.io/spring-boot/data.html",
                                                                        "sql"
                                                                ))
                                                ))
                                )
                        )
        );
        PackDocument guide = new PackDocument(
                TestPacks
                        .id("document:guide"),
                "https://spring.io/guides/gs/spring-boot",
                "Guide",
                DocumentType.GUIDE,
                TestPacks.VERSION,
                TestPacks
                        .id("source-snapshot"),
                TestPacks
                        .id("raw:guide"),
                "{}",
                List
                        .of(new PackSection(
                                TestPacks
                                        .id("section:guide"),
                                null,
                                null,
                                List
                                        .of("Guide"),
                                0,
                                List
                                        .of(new PackChunk(
                                                TestPacks
                                                        .id("chunk:guide:0"),
                                                0,
                                                "Build a Spring application",
                                                "Guide",
                                                "[]",
                                                "{}",
                                                List
                                                        .of(),
                                                List
                                                        .of("SpringBootApplication"),
                                                List
                                                        .of()
                                        ))
                        ))
        );

        return reference
                .documentId()
                .compareTo(guide
                        .documentId()) < 0
                ? List
                        .of(
                                reference,
                                guide
                        )
                : List
                        .of(
                                guide,
                                reference
                        );
    }
}
