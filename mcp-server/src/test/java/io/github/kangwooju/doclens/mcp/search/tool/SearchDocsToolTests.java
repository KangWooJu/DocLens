package io.github.kangwooju.doclens.mcp.search.tool;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import io.github.kangwooju.doclens.core.pack.fixture.TestPacks;
import io.github.kangwooju.doclens.mcp.global.response.ToolResponses;
import io.github.kangwooju.doclens.mcp.global.response.dto.ToolError;
import io.github.kangwooju.doclens.mcp.global.response.dto.ToolSuccess;
import io.github.kangwooju.doclens.mcp.global.response.type.ToolErrorCode;
import io.github.kangwooju.doclens.mcp.pack.PackInstalls;
import io.github.kangwooju.doclens.mcp.search.SearchFixtures;
import io.github.kangwooju.doclens.mcp.search.dto.ChunkResult;
import io.github.kangwooju.doclens.mcp.search.dto.SearchRequest;
import io.github.kangwooju.doclens.mcp.search.dto.SourcePointer;
import io.modelcontextprotocol.json.jackson3.JacksonMcpJsonMapper;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import tools.jackson.databind.json.JsonMapper;

@DisplayName("search_docs Tool")
class SearchDocsToolTests {

    private static final String QUERY = "spring boot mapped";

    private static final SourcePointer POINTER = new SourcePointer(
            "block-1",
            "0/1",
            "top",
            "heading-1",
            0,
            null,
            null
    );

    private final ToolResponses toolResponses = new ToolResponses(new JacksonMcpJsonMapper(JsonMapper
            .builder()
            .build()));

    @TempDir
    Path cacheRoot;

    // source map이 있는 청크 하나의 Pack 설치
    @BeforeEach
    void installMappedPack() {

        PackInstalls
                .install(
                        cacheRoot,
                        TestPacks
                                .builder()
                                .document("mapped")
                                .chunk(QUERY)
                                .chunkSourceMap("[{\"blockId\":\"block-1\",\"blockOrdinal\":0,"
                                        + "\"charEnd\":null,\"charStart\":null,"
                                        + "\"citation\":{\"readerUrl\":\"https://docs.example/mapped.html#top\","
                                        + "\"sourceUrl\":\"https://github.example/mapped.adoc#L1\"},"
                                        + "\"domPath\":\"0/1\",\"elementId\":\"top\","
                                        + "\"headingLocator\":\"heading-1\",\"headingPath\":[\"mapped\"],"
                                        + "\"links\":[]}]")
                );
    }

    @Test
    @DisplayName("includeSourcePointer 없으면 빈 sourcePointer와 그대로인 blockIds")
    void omitsSourcePointerByDefault() {

        try (SearchFixtures search = SearchFixtures
                .over(cacheRoot)) {
            ChunkResult result = results(success(call(
                    tool(search),
                    arguments(null)
            )))
                    .getFirst();

            assertTrue(result
                    .citation()
                    .sourcePointer()
                    .isEmpty());
            assertEquals(
                    List
                            .of("block-1"),
                    result
                            .citation()
                            .blockIds()
            );
        }
    }

    @Test
    @DisplayName("includeSourcePointer true면 Facade 검색 결과와 같은 sourcePointer")
    void keepsSourcePointerWhenAsked() {

        try (SearchFixtures search = SearchFixtures
                .over(cacheRoot)) {
            List<ChunkResult> results = results(success(call(
                    tool(search),
                    arguments(true)
            )));

            assertEquals(
                    search
                            .searchFacade()
                            .search(new SearchRequest(
                                    QUERY,
                                    TestPacks.PROJECT,
                                    TestPacks.VERSION,
                                    null,
                                    5,
                                    List
                                            .of()
                            ))
                            .results(),
                    results
            );
            assertEquals(
                    List
                            .of(POINTER),
                    results
                            .getFirst()
                            .citation()
                            .sourcePointer()
            );
        }
    }

    @Test
    @DisplayName("빈 sourcePointer 응답의 더 작은 wireBytes")
    void measuresEmittedJson() {

        try (SearchFixtures search = SearchFixtures
                .over(cacheRoot)) {
            SearchDocsTool tool = tool(search);
            long without = success(call(
                    tool,
                    arguments(false)
            ))
                    .budget()
                    .wireBytes();
            long with = success(call(
                    tool,
                    arguments(true)
            ))
                    .budget()
                    .wireBytes();

            assertTrue(without < with);
        }
    }

    @Test
    @DisplayName("boolean 아닌 includeSourcePointer의 INVALID_INPUT")
    void rejectsNonBooleanFlag() {

        try (SearchFixtures search = SearchFixtures
                .over(cacheRoot)) {
            SearchDocsTool tool = tool(search);

            for (Object flag : new Object[] {"true", 1, "false"}) {
                CallToolResult result = call(
                        tool,
                        arguments(flag)
                );

                assertTrue(result
                        .isError());
                assertEquals(
                        ToolErrorCode.INVALID_INPUT,
                        ((ToolError) result
                                .structuredContent())
                                .code()
                );
            }
        }
    }

    @Test
    @DisplayName("기본 false인 boolean includeSourcePointer 입력 schema")
    void declaresFlag() {

        try (SearchFixtures search = SearchFixtures
                .over(cacheRoot)) {
            Map<?, ?> properties = (Map<?, ?>) tool(search)
                    .specification()
                    .tool()
                    .inputSchema()
                    .get("properties");

            assertEquals(
                    Map
                            .of(
                                    "type",
                                    "boolean",
                                    "default",
                                    false
                            ),
                    properties
                            .get("includeSourcePointer")
            );
        }
    }

    // 시험 검색 계층 위의 Tool
    private SearchDocsTool tool(SearchFixtures search) {

        return new SearchDocsTool(
                search
                        .searchFacade(),
                toolResponses
        );
    }

    // Tool 호출 결과
    private static CallToolResult call(
            SearchDocsTool tool,
            Map<String, Object> arguments
    ) {

        return tool
                .specification()
                .callHandler()
                .apply(
                        null,
                        CallToolRequest
                                .builder(SearchDocsTool.NAME)
                                .arguments(arguments)
                                .build()
                );
    }

    // 기본 프로젝트와 버전의 질의 인자, flag가 null이면 includeSourcePointer 없음
    private static Map<String, Object> arguments(Object flag) {

        Map<String, Object> arguments = new HashMap<>();
        arguments
                .put(
                        "query",
                        QUERY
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

        if (flag != null) {
            arguments
                    .put(
                            "includeSourcePointer",
                            flag
                    );
        }

        return arguments;
    }

    // 성공 응답 확인과 본문
    private static ToolSuccess success(CallToolResult result) {

        assertFalse(result
                .isError());

        return (ToolSuccess) result
                .structuredContent();
    }

    // 성공 응답의 청크 결과 목록
    private static List<ChunkResult> results(ToolSuccess success) {

        return success
                .results()
                .stream()
                .map(ChunkResult.class::cast)
                .toList();
    }
}
