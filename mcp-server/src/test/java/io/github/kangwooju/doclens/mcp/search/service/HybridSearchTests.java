package io.github.kangwooju.doclens.mcp.search.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import io.github.kangwooju.doclens.core.embedding.TextEmbedder;
import io.github.kangwooju.doclens.core.embedding.dto.EmbeddingContract;
import io.github.kangwooju.doclens.core.embedding.fixture.FakeTextEmbedder;
import io.github.kangwooju.doclens.core.pack.fixture.TestPacks;
import io.github.kangwooju.doclens.core.pack.type.DocumentType;
import io.github.kangwooju.doclens.embedding.onnx.OnnxTextEmbedder;
import io.github.kangwooju.doclens.embedding.onnx.fixture.TinyE5Fixture;
import io.github.kangwooju.doclens.mcp.pack.PackInstalls;
import io.github.kangwooju.doclens.mcp.search.SearchFixtures;
import io.github.kangwooju.doclens.mcp.search.dto.ChunkResult;
import io.github.kangwooju.doclens.mcp.search.dto.PackSearchStatus;
import io.github.kangwooju.doclens.mcp.search.dto.Retrieval;
import io.github.kangwooju.doclens.mcp.search.dto.SearchPage;
import io.github.kangwooju.doclens.mcp.search.dto.SearchProperties;
import io.github.kangwooju.doclens.mcp.search.dto.SearchRequest;
import io.github.kangwooju.doclens.mcp.search.dto.SearchStatus;
import io.github.kangwooju.doclens.mcp.search.type.SearchMode;

@DisplayName("벡터와 hybrid 검색")
class HybridSearchTests {

    private static final String IDENTIFIER = "C051Ident";

    private static final String VECTOR_VERSION = "4.0.0";

    private static final String PLAIN_VERSION = "4.0.1";

    private static final String FAKE_VERSION = "4.0.2";

    @TempDir
    Path cacheRoot;

    private Path modelDir;

    // 작은 시험 모델 설치와 그 모델로 임베딩한 벡터 Pack 설치
    @BeforeEach
    void installModelAndPack() {

        modelDir = TinyE5Fixture
                .install(cacheRoot
                        .resolve("model-files"));

        try (OnnxTextEmbedder embedder = OnnxTextEmbedder
                .open(
                        TinyE5Fixture
                                .contract(),
                        modelDir,
                        cacheRoot,
                        1
                )) {
            PackInstalls
                    .install(
                            cacheRoot,
                            documents(TestPacks
                                    .builder()
                                    .version(VECTOR_VERSION))
                                    .embedder(embedder)
                    );
        }
    }

    @Test
    @DisplayName("vector 모드: 코사인 내림차순, 벡터로만 찾은 청크의 본문과 URL 채움")
    void vectorModeRanksByCosine() {

        try (SearchFixtures search = fixtures(SearchMode.VECTOR)) {
            SearchPage page = search(
                    search,
                    "spring",
                    VECTOR_VERSION,
                    List
                            .of()
            );
            List<ChunkResult> results = page
                    .results();

            assertEquals(
                    new Retrieval(
                            "vector",
                            "vector",
                            null
                    ),
                    page
                            .retrieval()
            );
            assertEquals(
                    5,
                    results
                            .size()
            );
            assertTrue(results
                    .stream()
                    .allMatch(result -> "VECTOR"
                            .equals(result
                                    .attributes()
                                    .retrievalMode())
                            && result
                                    .attributes()
                                    .vectorScore() != null));
            assertEquals(
                    results
                            .stream()
                            .sorted(Comparator
                                    .comparing(
                                            (ChunkResult result) -> result
                                                    .attributes()
                                                    .vectorScore(),
                                            Comparator
                                                    .reverseOrder()
                                    )
                                    .thenComparing(ChunkResult::id))
                            .toList(),
                    results
            );

            ChunkResult vectorOnly = results
                    .stream()
                    .filter(result -> result
                            .text()
                            .equals("unrelated zebra content"))
                    .findFirst()
                    .orElseThrow();

            assertNull(vectorOnly
                    .attributes()
                    .lexicalScore());
            assertNotNull(vectorOnly
                    .citation()
                    .url());
        }
    }

    @Test
    @DisplayName("hybrid 모드: BM25 목록과 벡터 목록의 RRF(k = 60) 순서, 동점은 chunkId 순")
    void hybridFusesByReciprocalRank() {

        try (SearchFixtures bm25 = fixtures(SearchMode.BM25);
                SearchFixtures vector = fixtures(SearchMode.VECTOR);
                SearchFixtures hybrid = fixtures(SearchMode.HYBRID)) {
            Map<String, Double> expected = new HashMap<>();

            for (SearchFixtures ranking : List
                    .of(
                            bm25,
                            vector
                    )) {
                List<ChunkResult> results = search(
                        ranking,
                        "spring data",
                        VECTOR_VERSION,
                        List
                                .of()
                )
                        .results();

                for (int index = 0; index < results
                        .size(); index++) {
                    expected
                            .merge(
                                    results
                                            .get(index)
                                            .id(),
                                    1.0 / (60 + index + 1),
                                    Double::sum
                            );
                }
            }

            List<ChunkResult> fused = search(
                    hybrid,
                    "spring data",
                    VECTOR_VERSION,
                    List
                            .of()
            )
                    .results();

            assertEquals(
                    expected
                            .entrySet()
                            .stream()
                            .sorted(Map.Entry
                                    .<String, Double>comparingByValue()
                                    .reversed()
                                    .thenComparing(Map.Entry
                                            .comparingByKey()))
                            .map(Map.Entry::getKey)
                            .toList(),
                    fused
                            .stream()
                            .map(ChunkResult::id)
                            .toList()
            );
            assertTrue(fused
                    .stream()
                    .allMatch(result -> "HYBRID"
                            .equals(result
                                    .attributes()
                                    .retrievalMode())
                            && result
                                    .attributes()
                                    .rrfScore() != null));
        }
    }

    @Test
    @DisplayName("vector와 hybrid 모두 정확 식별자 행을 맨 앞에 한 번만")
    void exactIdentifierRowsStayFirst() {

        for (SearchMode mode : List
                .of(
                        SearchMode.VECTOR,
                        SearchMode.HYBRID
                )) {
            try (SearchFixtures search = fixtures(mode)) {
                List<ChunkResult> results = search(
                        search,
                        "spring " + IDENTIFIER,
                        VECTOR_VERSION,
                        List
                                .of()
                )
                        .results();
                ChunkResult first = results
                        .getFirst();

                assertTrue(first
                        .attributes()
                        .exactIdentifierMatch());
                assertEquals(
                        1,
                        results
                                .stream()
                                .filter(result -> result
                                        .id()
                                        .equals(first
                                                .id()))
                                .count()
                );
                assertFalse(results
                        .stream()
                        .skip(1)
                        .anyMatch(result -> result
                                .attributes()
                                .exactIdentifierMatch()));
            }
        }
    }

    @Test
    @DisplayName("vector 모드의 문서 유형 조건 적용")
    void filtersVectorsByDocumentType() {

        try (SearchFixtures search = fixtures(SearchMode.VECTOR)) {
            List<ChunkResult> results = search(
                    search,
                    "zebra",
                    VECTOR_VERSION,
                    List
                            .of("guide")
            )
                    .results();

            assertEquals(
                    2,
                    results
                            .size()
            );
            assertTrue(results
                    .stream()
                    .map(ChunkResult::text)
                    .allMatch(text -> text
                            .startsWith("spring guide") || text
                                    .startsWith("identifier")));
        }
    }

    @Test
    @DisplayName("Pack별 사유: 벡터 없음 PACK_HAS_NO_VECTORS, 다른 계약 MODEL_MISMATCH, 같은 계약은 hybrid")
    void fallsBackPerPack() {

        PackInstalls
                .install(
                        cacheRoot,
                        documents(TestPacks
                                .builder()
                                .version(PLAIN_VERSION)
                                .buildId("22222222-2222-4222-8222-222222222222"))
                );
        TextEmbedder fake = new FakeTextEmbedder();
        PackInstalls
                .install(
                        cacheRoot,
                        documents(TestPacks
                                .builder()
                                .version(FAKE_VERSION)
                                .buildId("33333333-3333-4333-8333-333333333333"))
                                .embedder(fake)
                );

        try (SearchFixtures search = fixtures(SearchMode.HYBRID)) {
            SearchStatus status = search
                    .queryEmbeddingService()
                    .status();

            assertEquals(
                    "hybrid",
                    status
                            .modeRequested()
            );
            assertEquals(
                    TinyE5Fixture
                            .contract()
                            .modelKey(),
                    status
                            .modelKey()
            );
            assertNotNull(status
                    .modelLoadMs());
            assertEquals(
                    Map
                            .of(
                                    "11111111-1111-4111-8111-111111111111",
                                    new PackSearchStatus(
                                            "11111111-1111-4111-8111-111111111111",
                                            "hybrid",
                                            null,
                                            TinyE5Fixture
                                                    .contract()
                                                    .modelKey()
                                    ),
                                    "22222222-2222-4222-8222-222222222222",
                                    new PackSearchStatus(
                                            "22222222-2222-4222-8222-222222222222",
                                            "bm25",
                                            "PACK_HAS_NO_VECTORS",
                                            null
                                    ),
                                    "33333333-3333-4333-8333-333333333333",
                                    new PackSearchStatus(
                                            "33333333-3333-4333-8333-333333333333",
                                            "bm25",
                                            "MODEL_MISMATCH",
                                            FakeTextEmbedder.CONTRACT
                                                    .modelKey()
                                    )
                            ),
                    byBuild(status)
            );
            assertEquals(
                    new Retrieval(
                            "hybrid",
                            "bm25",
                            "MODEL_MISMATCH"
                    ),
                    search(
                            search,
                            "spring",
                            FAKE_VERSION,
                            List
                                    .of()
                    )
                            .retrieval()
            );
            assertTrue(search(
                    search,
                    "spring",
                    PLAIN_VERSION,
                    List
                            .of()
            )
                    .results()
                    .stream()
                    .allMatch(result -> "BM25"
                            .equals(result
                                    .attributes()
                                    .retrievalMode())));
        }
    }

    @Test
    @DisplayName("모델 사유: 없음 MODEL_NOT_INSTALLED, 파일 hash 불일치 MODEL_MISMATCH, 출력 차원 불일치 MODEL_UNAVAILABLE, 모두 BM25로 공개")
    void fallsBackWhenModelCannotLoad() throws IOException {

        assertModelFailure(
                SearchFixtures
                        .properties(
                                cacheRoot,
                                SearchMode.HYBRID,
                                cacheRoot
                                        .resolve("missing-model")
                        ),
                "MODEL_NOT_INSTALLED"
        );

        Path corrupted = TinyE5Fixture
                .install(cacheRoot
                        .resolve("corrupted-model"));
        Files
                .writeString(
                        corrupted
                                .resolve(OnnxTextEmbedder.TOKENIZER_FILE),
                        "{}"
                );
        assertModelFailure(
                SearchFixtures
                        .properties(
                                cacheRoot,
                                SearchMode.HYBRID,
                                corrupted
                        ),
                "MODEL_MISMATCH"
        );

        EmbeddingContract tiny = TinyE5Fixture
                .contract();
        assertModelFailure(
                new SearchProperties(
                        SearchMode.HYBRID,
                        null,
                        new EmbeddingContract(
                                tiny
                                        .model(),
                                tiny
                                        .revision(),
                                tiny
                                        .files(),
                                768,
                                tiny
                                        .queryPrefix(),
                                tiny
                                        .passagePrefix(),
                                tiny
                                        .pooling(),
                                tiny
                                        .normalization(),
                                tiny
                                        .maxTokens(),
                                tiny
                                        .truncation(),
                                tiny
                                        .inputFormatVersion(),
                                new float[768]
                        ),
                        modelDir,
                        cacheRoot
                ),
                "MODEL_UNAVAILABLE"
        );
    }

    @Test
    @DisplayName("bm25 모드: 검색 방식 칸 없음, 결과는 지금과 같은 BM25")
    void bm25ModeHasNoSearchState() {

        try (SearchFixtures search = fixtures(SearchMode.BM25)) {
            SearchPage page = search(
                    search,
                    "spring",
                    VECTOR_VERSION,
                    List
                            .of()
            );

            assertNull(page
                    .retrieval());
            assertNull(search
                    .queryEmbeddingService()
                    .status());
            assertTrue(page
                    .results()
                    .stream()
                    .allMatch(result -> "BM25"
                            .equals(result
                                    .attributes()
                                    .retrievalMode())
                            && result
                                    .attributes()
                                    .vectorScore() == null));
        }
    }

    // 모델 적재 실패 사유가 벡터 Pack에 기록되고 검색은 BM25로 답하는지 확인
    private void assertModelFailure(
            SearchProperties properties,
            String reason
    ) {

        try (SearchFixtures search = SearchFixtures
                .over(
                        cacheRoot,
                        properties
                )) {
            SearchStatus status = search
                    .queryEmbeddingService()
                    .status();

            assertNull(status
                    .modelKey());
            assertEquals(
                    reason,
                    status
                            .packs()
                            .getFirst()
                            .reason()
            );
            assertTrue(search
                    .installedPackService()
                    .published());
            assertEquals(
                    new Retrieval(
                            "hybrid",
                            "bm25",
                            reason
                    ),
                    search(
                            search,
                            "spring",
                            VECTOR_VERSION,
                            List
                                    .of()
                    )
                            .retrieval()
            );
        }
    }

    // 시험 모델로 검색 모델을 적재하고 공개한 검색 계층
    private SearchFixtures fixtures(SearchMode mode) {

        return SearchFixtures
                .over(
                        cacheRoot,
                        SearchFixtures
                                .properties(
                                        cacheRoot,
                                        mode,
                                        modelDir
                                )
                );
    }

    // buildId별 Pack 검색 상태
    private static Map<String, PackSearchStatus> byBuild(SearchStatus status) {

        Map<String, PackSearchStatus> byBuild = new HashMap<>();
        status
                .packs()
                .forEach(pack -> byBuild
                        .put(
                                pack
                                        .buildId(),
                                pack
                        ));

        return byBuild;
    }

    // 문서 유형이 다른 두 문서와 식별자 청크
    private static TestPacks.Builder documents(TestPacks.Builder builder) {

        return builder
                .document(
                        "reference",
                        DocumentType.REFERENCE
                )
                .chunk("spring boot actuator")
                .chunk("spring data jdbc")
                .chunk("unrelated zebra content")
                .document(
                        "guide",
                        DocumentType.GUIDE
                )
                .chunk("spring guide intro")
                .chunk(
                        "identifier holder text",
                        List
                                .of(IDENTIFIER)
                );
    }

    // 버전 하나의 Pack 검색, topK 20
    private static SearchPage search(
            SearchFixtures search,
            String query,
            String version,
            List<String> documentTypes
    ) {

        return search
                .searchFacade()
                .search(new SearchRequest(
                        query,
                        TestPacks.PROJECT,
                        version,
                        null,
                        20,
                        documentTypes
                ));
    }
}
