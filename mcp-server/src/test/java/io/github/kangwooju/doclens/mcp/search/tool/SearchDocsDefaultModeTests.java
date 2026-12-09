package io.github.kangwooju.doclens.mcp.search.tool;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import io.github.kangwooju.doclens.core.pack.fixture.TestPacks;
import io.github.kangwooju.doclens.embedding.onnx.fixture.TinyE5Fixture;
import io.github.kangwooju.doclens.mcp.global.response.ToolResponses;
import io.github.kangwooju.doclens.mcp.pack.PackInstalls;
import io.github.kangwooju.doclens.mcp.search.SearchFixtures;
import io.github.kangwooju.doclens.mcp.search.dto.PackSearchStatus;
import io.github.kangwooju.doclens.mcp.search.dto.SearchProperties;
import io.github.kangwooju.doclens.mcp.search.dto.SearchStatus;
import io.github.kangwooju.doclens.mcp.search.type.SearchMode;
import io.modelcontextprotocol.json.jackson3.JacksonMcpJsonMapper;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

@DisplayName("기본 검색 방식 hybrid")
class SearchDocsDefaultModeTests {

    // TestPacks 기본 buildId
    private static final String BUILD_ID = "11111111-1111-4111-8111-111111111111";

    private static final JsonMapper JSON = JsonMapper
            .builder()
            .build();

    private final ToolResponses toolResponses = new ToolResponses(new JacksonMcpJsonMapper(JsonMapper
            .builder()
            .build()));

    @TempDir
    Path cacheRoot;

    // 벡터 없는 Pack 설치(v0.4.0까지 발행한 Pack과 같은 형태)
    @BeforeEach
    void installPlainPack() {

        PackInstalls
                .install(
                        cacheRoot,
                        TestPacks
                                .builder()
                                .document("overview")
                                .chunk("Spring Boot overview")
                                .chunk("Spring data access")
                );
    }

    @Test
    @DisplayName("DOCLENS_SEARCH_MODE 없으면 hybrid, bm25는 bm25, 모르는 값은 bm25와 invalidMode")
    void defaultsToHybrid() {

        assertEquals(
                SearchMode.HYBRID,
                properties(Map
                        .of())
                        .mode()
        );
        assertEquals(
                SearchMode.BM25,
                properties(Map
                        .of(
                                SearchProperties.MODE_VARIABLE,
                                "bm25"
                        ))
                        .mode()
        );

        SearchProperties unknown = properties(Map
                .of(
                        SearchProperties.MODE_VARIABLE,
                        "semantic"
                ));

        assertEquals(
                SearchMode.BM25,
                unknown
                        .mode()
        );
        assertEquals(
                "semantic",
                unknown
                        .invalidMode()
        );
    }

    @Test
    @DisplayName("기본 hybrid, 모델 없음, 벡터 없는 Pack: 모델 적재 없이 Pack별 bm25 PACK_HAS_NO_VECTORS")
    void reportsPerPackBm25WithoutModel() {

        try (SearchFixtures search = SearchFixtures
                .over(
                        cacheRoot,
                        SearchFixtures
                                .properties(
                                        cacheRoot,
                                        SearchMode.HYBRID,
                                        cacheRoot
                                                .resolve("missing-model")
                                )
                )) {
            SearchStatus status = search
                    .queryEmbeddingService()
                    .status();

            assertEquals(
                    "hybrid",
                    status
                            .modeRequested()
            );
            assertNull(status
                    .modelKey());
            assertEquals(
                    List
                            .of(new PackSearchStatus(
                                    BUILD_ID,
                                    "bm25",
                                    "PACK_HAS_NO_VECTORS",
                                    null
                            )),
                    status
                            .packs()
            );
        }
    }

    @Test
    @DisplayName("기본 hybrid, 모델 없음: 결과 본문은 bm25와 같고 retrieval 칸에 사유만 더함")
    void answersLikeBm25WithReason() {

        for (boolean includeProvenance : List
                .of(
                        false,
                        true
                )) {
            JsonNode bm25 = response(
                    SearchMode.BM25,
                    includeProvenance
            );
            ObjectNode hybrid = (ObjectNode) response(
                    SearchMode.HYBRID,
                    includeProvenance
            );

            assertEquals(
                    JSON
                            .readTree("{\"requested\":\"hybrid\",\"used\":\"bm25\",\"reason\":\"PACK_HAS_NO_VECTORS\"}"),
                    hybrid
                            .remove("retrieval")
            );
            assertEquals(
                    JSON
                            .writeValueAsString(bm25
                                    .get("results")),
                    JSON
                            .writeValueAsString(hybrid
                                    .get("results"))
            );
        }
    }

    // 환경 변수만으로 만든 검색 설정
    private SearchProperties properties(Map<String, String> environment) {

        return SearchProperties
                .from(
                        environment,
                        cacheRoot,
                        TinyE5Fixture
                                .contract()
                );
    }

    // 검색 방식으로 띄운 search_docs 응답 JSON, 모델 폴더는 없음
    private JsonNode response(
            SearchMode mode,
            boolean includeProvenance
    ) {

        try (SearchFixtures search = SearchFixtures
                .over(
                        cacheRoot,
                        SearchFixtures
                                .properties(
                                        cacheRoot,
                                        mode,
                                        cacheRoot
                                                .resolve("missing-model")
                                )
                )) {
            Map<String, Object> arguments = new HashMap<>();
            arguments
                    .put(
                            "query",
                            "spring"
                    );
            arguments
                    .put(
                            "project",
                            TestPacks.PROJECT
                    );
            arguments
                    .put(
                            "exactVersion",
                            TestPacks.VERSION
                    );
            arguments
                    .put(
                            "includeProvenance",
                            includeProvenance
                    );

            return JSON
                    .valueToTree(new SearchDocsTool(
                            search
                                    .searchFacade(),
                            toolResponses
                    )
                            .specification()
                            .callHandler()
                            .apply(
                                    null,
                                    CallToolRequest
                                            .builder(SearchDocsTool.NAME)
                                            .arguments(arguments)
                                            .build()
                            )
                            .structuredContent());
        }
    }
}
