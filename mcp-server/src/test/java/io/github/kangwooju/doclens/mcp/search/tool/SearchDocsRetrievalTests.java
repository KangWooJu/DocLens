package io.github.kangwooju.doclens.mcp.search.tool;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import io.github.kangwooju.doclens.core.pack.fixture.TestPacks;
import io.github.kangwooju.doclens.embedding.onnx.OnnxTextEmbedder;
import io.github.kangwooju.doclens.embedding.onnx.fixture.TinyE5Fixture;
import io.github.kangwooju.doclens.mcp.global.response.ToolResponses;
import io.github.kangwooju.doclens.mcp.pack.PackInstalls;
import io.github.kangwooju.doclens.mcp.search.SearchFixtures;
import io.github.kangwooju.doclens.mcp.search.type.SearchMode;
import io.modelcontextprotocol.json.jackson3.JacksonMcpJsonMapper;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@DisplayName("search_docs 검색 방식 칸")
class SearchDocsRetrievalTests {

    private static final JsonMapper JSON = JsonMapper
            .builder()
            .build();

    private final ToolResponses toolResponses = new ToolResponses(new JacksonMcpJsonMapper(JsonMapper
            .builder()
            .build()));

    @TempDir
    Path cacheRoot;

    private Path modelDir;

    // 작은 시험 모델과 벡터 Pack 설치
    @BeforeEach
    void installVectorPack() {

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
                            TestPacks
                                    .builder()
                                    .document("overview")
                                    .chunk("Spring Boot overview")
                                    .chunk("Spring data access")
                                    .embedder(embedder)
                    );
        }
    }

    @Test
    @DisplayName("bm25 모드: includeProvenance true여도 retrieval 칸 없음")
    void bm25ResponseHasNoRetrieval() {

        assertFalse(response(
                SearchMode.BM25,
                modelDir,
                true
        )
                .has("retrieval"));
    }

    @Test
    @DisplayName("hybrid 모드: includeProvenance true면 requested와 used, false면 칸 없음")
    void hybridResponseReportsRetrievalOnProvenance() {

        assertEquals(
                JSON
                        .readTree("{\"requested\":\"hybrid\",\"used\":\"hybrid\"}"),
                response(
                        SearchMode.HYBRID,
                        modelDir,
                        true
                )
                        .get("retrieval")
        );
        assertFalse(response(
                SearchMode.HYBRID,
                modelDir,
                false
        )
                .has("retrieval"));
    }

    @Test
    @DisplayName("요청과 다르게 답하면 includeProvenance 없이도 사유와 함께 retrieval")
    void fallbackResponseReportsReason() {

        assertEquals(
                JSON
                        .readTree("{\"requested\":\"vector\",\"used\":\"bm25\",\"reason\":\"MODEL_NOT_INSTALLED\"}"),
                response(
                        SearchMode.VECTOR,
                        cacheRoot
                                .resolve("missing-model"),
                        false
                )
                        .get("retrieval")
        );
    }

    // 검색 방식과 모델 폴더로 띄운 search_docs 응답 JSON
    private JsonNode response(
            SearchMode mode,
            Path models,
            boolean includeProvenance
    ) {

        try (SearchFixtures search = SearchFixtures
                .over(
                        cacheRoot,
                        SearchFixtures
                                .properties(
                                        cacheRoot,
                                        mode,
                                        models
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
