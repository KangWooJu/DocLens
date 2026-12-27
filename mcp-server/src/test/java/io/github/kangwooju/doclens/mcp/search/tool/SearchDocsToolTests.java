package io.github.kangwooju.doclens.mcp.search.tool;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import io.github.kangwooju.doclens.core.pack.dto.PackSection;
import io.github.kangwooju.doclens.core.pack.fixture.TestPacks;
import io.github.kangwooju.doclens.mcp.global.response.ToolResponses;
import io.github.kangwooju.doclens.mcp.global.response.dto.ToolError;
import io.github.kangwooju.doclens.mcp.global.response.dto.ToolSuccess;
import io.github.kangwooju.doclens.mcp.global.response.type.ToolErrorCode;
import io.github.kangwooju.doclens.mcp.pack.PackInstalls;
import io.github.kangwooju.doclens.mcp.search.SearchFixtures;
import io.github.kangwooju.doclens.mcp.search.SectionPacks;
import io.github.kangwooju.doclens.mcp.search.dto.ChunkResult;
import io.github.kangwooju.doclens.mcp.search.dto.SearchRequest;
import io.github.kangwooju.doclens.mcp.search.dto.SourcePointer;
import io.modelcontextprotocol.json.jackson3.JacksonMcpJsonMapper;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import tools.jackson.databind.JsonNode;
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

    private static final JsonMapper JSON = JsonMapper
            .builder()
            .build();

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
    @DisplayName("하위 절이 둘 이상 나온 부모의 도입부가 응답 마지막에 오고, 출처 상세 요청에도 유지")
    void appendsParentIntro() {

        Path sections = cacheRoot
                .resolve("sections");
        SectionPacks
                .install(
                        sections,
                        List
                                .of(SectionPacks
                                        .document(
                                                "install",
                                                List
                                                        .of(
                                                                section(
                                                                        "install",
                                                                        null,
                                                                        0,
                                                                        "Requirements first"
                                                                ),
                                                                section(
                                                                        "gradle",
                                                                        "install",
                                                                        1,
                                                                        "Tool one"
                                                                ),
                                                                section(
                                                                        "maven",
                                                                        "install",
                                                                        2,
                                                                        "Tool two"
                                                                )
                                                        )
                                        ))
                );

        try (SearchFixtures search = SearchFixtures
                .over(sections)) {
            for (boolean provenance : new boolean[] {false, true}) {
                Map<String, Object> arguments = provenanceArguments(provenance);
                arguments
                        .put(
                                "query",
                                "tool"
                        );
                JsonNode results = json(success(call(
                        tool(search),
                        arguments
                )))
                        .get("results");

                assertEquals(
                        3,
                        results
                                .size()
                );
                assertEquals(
                        "Requirements first",
                        results
                                .get(2)
                                .get("text")
                                .asString()
                );
                assertEquals(
                        provenance,
                        results
                                .get(2)
                                .get("attributes")
                                .has("retrievalMode")
                );
            }
        }
    }

    // 청크 하나인 절
    private static PackSection section(
            String key,
            String parentKey,
            int ordinal,
            String content
    ) {

        return SectionPacks
                .section(
                        key,
                        parentKey,
                        ordinal,
                        List
                                .of(SectionPacks
                                        .chunk(
                                                key,
                                                0,
                                                content
                                        ))
                );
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

    @Test
    @DisplayName("includeProvenance 없으면 출처 상세 필드가 빠진 인용과 속성 JSON")
    void omitsProvenanceByDefault() {

        try (SearchFixtures search = SearchFixtures
                .over(cacheRoot)) {
            JsonNode result = json(success(call(
                    tool(search),
                    provenanceArguments(null)
            )))
                    .at("/results/0");

            assertEquals(
                    Set
                            .of(
                                    "kind",
                                    "id",
                                    "text",
                                    "citation",
                                    "attributes"
                            ),
                    names(result)
            );
            assertEquals(
                    Set
                            .of(
                                    "url",
                                    "headingPath",
                                    "anchor",
                                    "exactVersion",
                                    "applicability",
                                    "sourcePointer"
                            ),
                    names(result
                            .get("citation"))
            );
            assertEquals(
                    Set
                            .of(
                                    "documentId",
                                    "sectionId",
                                    "parentSectionId",
                                    "rank",
                                    "exactIdentifierMatch"
                            ),
                    names(result
                            .get("attributes"))
            );
            assertEquals(
                    "https://docs.example/mapped.html#top",
                    result
                            .at("/citation/url")
                            .asString()
            );
        }
    }

    @Test
    @DisplayName("includeProvenance true면 Facade 검색 결과 그대로인 인용과 속성")
    void keepsProvenanceWhenAsked() {

        try (SearchFixtures search = SearchFixtures
                .over(cacheRoot)) {
            List<ChunkResult> results = results(success(call(
                    tool(search),
                    provenanceArguments(true)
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
                            .results()
                            .stream()
                            .map(ChunkResult::withoutSourcePointer)
                            .toList(),
                    results
            );
        }
    }

    @Test
    @DisplayName("출처 상세를 뺀 응답의 더 작은 wireBytes")
    void measuresCompactJson() {

        try (SearchFixtures search = SearchFixtures
                .over(cacheRoot)) {
            SearchDocsTool tool = tool(search);
            long without = success(call(
                    tool,
                    provenanceArguments(false)
            ))
                    .budget()
                    .wireBytes();
            long with = success(call(
                    tool,
                    provenanceArguments(true)
            ))
                    .budget()
                    .wireBytes();

            assertTrue(without < with);
        }
    }

    @Test
    @DisplayName("boolean 아닌 includeProvenance의 INVALID_INPUT")
    void rejectsNonBooleanProvenance() {

        try (SearchFixtures search = SearchFixtures
                .over(cacheRoot)) {
            SearchDocsTool tool = tool(search);

            for (Object flag : new Object[] {"true", 1, "false"}) {
                CallToolResult result = call(
                        tool,
                        provenanceArguments(flag)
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
    @DisplayName("기본 false인 boolean includeProvenance 입력 schema")
    void declaresProvenanceFlag() {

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
                            .get("includeProvenance")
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

    // 출처 상세를 켠 질의 인자, flag가 null이면 includeSourcePointer 없음
    private static Map<String, Object> arguments(Object flag) {

        Map<String, Object> arguments = provenanceArguments(null);

        if (flag != null) {
            arguments
                    .put(
                            "includeSourcePointer",
                            flag
                    );
        }

        arguments
                .put(
                        "includeProvenance",
                        true
                );

        return arguments;
    }

    // 기본 프로젝트와 버전의 질의 인자, flag가 null이면 includeProvenance 없음
    private static Map<String, Object> provenanceArguments(Object flag) {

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
                            "includeProvenance",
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

    // 성공 응답을 직렬화한 JSON
    private static JsonNode json(ToolSuccess success) {

        return JSON
                .valueToTree(success);
    }

    // JSON 객체의 필드 이름 집합
    private static Set<String> names(JsonNode node) {

        return Set
                .copyOf(node
                        .propertyNames());
    }
}
