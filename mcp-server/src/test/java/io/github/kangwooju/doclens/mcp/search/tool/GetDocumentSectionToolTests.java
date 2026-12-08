package io.github.kangwooju.doclens.mcp.search.tool;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.ArrayList;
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
import io.github.kangwooju.doclens.mcp.global.response.dto.Budget;
import io.github.kangwooju.doclens.mcp.global.response.dto.ToolError;
import io.github.kangwooju.doclens.mcp.global.response.dto.ToolSuccess;
import io.github.kangwooju.doclens.mcp.global.response.type.ToolErrorCode;
import io.github.kangwooju.doclens.mcp.search.SearchFixtures;
import io.github.kangwooju.doclens.mcp.search.SectionPacks;
import io.github.kangwooju.doclens.mcp.search.dto.SectionRequest;
import io.github.kangwooju.doclens.mcp.search.dto.SectionResult;
import io.modelcontextprotocol.json.jackson3.JacksonMcpJsonMapper;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@DisplayName("get_document_section Tool")
class GetDocumentSectionToolTests {

    private static final int SECTION_BYTES = 1500;

    private static final int PARTIAL_BUDGET = 1500;

    private static final JsonMapper JSON = JsonMapper
            .builder()
            .build();

    private final ToolResponses toolResponses = new ToolResponses(new JacksonMcpJsonMapper(JsonMapper
            .builder()
            .build()));

    @TempDir
    Path cacheRoot;

    // 큰 절 네 개의 트리 문서 big과 절 하나가 아주 큰 문서 huge 설치
    @BeforeEach
    void installTree() {

        List<PackSection> big = new ArrayList<>();
        String[] keys = {"big", "big-a", "big-b", "big-c"};

        for (int ordinal = 0; ordinal < keys.length; ordinal++) {
            big
                    .add(SectionPacks
                            .section(
                                    keys[ordinal],
                                    ordinal == 0
                                            ? null
                                            : "big",
                                    ordinal,
                                    List
                                            .of(SectionPacks
                                                    .chunk(
                                                            keys[ordinal],
                                                            0,
                                                            (keys[ordinal] + " ")
                                                                    .repeat(SECTION_BYTES / (keys[ordinal]
                                                                            .length() + 1))
                                                    ))
                            ));
        }

        SectionPacks
                .install(
                        cacheRoot,
                        List
                                .of(
                                        SectionPacks
                                                .document(
                                                        "big",
                                                        big
                                                ),
                                        SectionPacks
                                                .document(
                                                        "huge",
                                                        List
                                                                .of(SectionPacks
                                                                        .section(
                                                                                "huge",
                                                                                null,
                                                                                0,
                                                                                List
                                                                                        .of(SectionPacks
                                                                                                .chunk(
                                                                                                        "huge",
                                                                                                        0,
                                                                                                        "huge "
                                                                                                                .repeat(600)
                                                                                                ))
                                                                        ))
                                                )
                                )
                );
    }

    @Test
    @DisplayName("예산을 넘으면 절 단위로 뒤에서 빼고 truncated와 빠진 첫 절의 nextFromOrdinal")
    void trimsWholeSectionsFromTheEnd() {

        try (SearchFixtures search = SearchFixtures
                .over(cacheRoot)) {
            GetDocumentSectionTool tool = tool(search);
            ToolSuccess full = success(call(
                    tool,
                    arguments(
                            "big",
                            Budget.MAX,
                            null
                    )
            ));
            ToolSuccess partial = success(call(
                    tool,
                    arguments(
                            "big",
                            PARTIAL_BUDGET,
                            null
                    )
            ));
            List<SectionResult> all = sections(full);
            List<SectionResult> kept = sections(partial);

            assertFalse(full
                    .truncated());
            assertNull(full
                    .nextFromOrdinal());
            assertEquals(
                    4,
                    all
                            .size()
            );
            assertTrue(partial
                    .truncated());
            assertTrue(kept
                    .size() > 0 && kept
                            .size() < all
                                    .size());
            assertEquals(
                    all
                            .subList(
                                    0,
                                    kept
                                            .size()
                            ),
                    kept
            );
            assertEquals(
                    all
                            .get(kept
                                    .size())
                            .attributes()
                            .ordinal(),
                    partial
                            .nextFromOrdinal()
            );
            assertTrue(partial
                    .budget()
                    .fitsRequested());
        }
    }

    @Test
    @DisplayName("nextFromOrdinal로 이어 읽어 합친 절 목록과 한 번에 읽은 전체 트리의 일치")
    void continuedReadsEqualTheWholeTree() {

        try (SearchFixtures search = SearchFixtures
                .over(cacheRoot)) {
            GetDocumentSectionTool tool = tool(search);
            List<SectionResult> whole = sections(success(call(
                    tool,
                    arguments(
                            "big",
                            Budget.MAX,
                            null
                    )
            )));
            List<SectionResult> joined = new ArrayList<>();
            Integer fromOrdinal = null;
            int reads = 0;

            do {
                ToolSuccess page = success(call(
                        tool,
                        arguments(
                                "big",
                                PARTIAL_BUDGET,
                                fromOrdinal
                        )
                ));
                joined
                        .addAll(sections(page));
                fromOrdinal = page
                        .nextFromOrdinal();
                reads++;
            } while (fromOrdinal != null && reads < 10);

            assertTrue(reads > 1);
            assertEquals(
                    whole,
                    joined
            );
        }
    }

    @Test
    @DisplayName("첫 절 하나도 예산을 넘으면 BUDGET_TOO_SMALL")
    void rejectsSectionOverBudget() {

        try (SearchFixtures search = SearchFixtures
                .over(cacheRoot)) {
            CallToolResult result = call(
                    tool(search),
                    arguments(
                            "huge",
                            Budget.MIN,
                            null
                    )
            );

            assertTrue(result
                    .isError());
            assertEquals(
                    ToolErrorCode.BUDGET_TOO_SMALL,
                    ((ToolError) result
                            .structuredContent())
                            .code()
            );
        }
    }

    @Test
    @DisplayName("음수, 정수 아님, 하위 트리 밖 fromOrdinal의 INVALID_INPUT")
    void rejectsBadFromOrdinal() {

        try (SearchFixtures search = SearchFixtures
                .over(cacheRoot)) {
            GetDocumentSectionTool tool = tool(search);

            for (Object fromOrdinal : new Object[] {-1, "1", 1.5, 99}) {
                Map<String, Object> arguments = arguments(
                        "big",
                        Budget.DEFAULT,
                        null
                );
                arguments
                        .put(
                                "fromOrdinal",
                                fromOrdinal
                        );
                CallToolResult result = call(
                        tool,
                        arguments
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
    @DisplayName("includeSourcePointer 없으면 모든 절의 빈 sourcePointer와 그대로인 blockIds")
    void omitsSourcePointerByDefault() {

        try (SearchFixtures search = SearchFixtures
                .over(cacheRoot)) {
            List<SectionResult> sections = sections(success(call(
                    tool(search),
                    arguments(
                            "big",
                            Budget.MAX,
                            null
                    )
            )));

            assertEquals(
                    4,
                    sections
                            .size()
            );

            for (SectionResult section : sections) {
                assertTrue(section
                        .citation()
                        .sourcePointer()
                        .isEmpty());
                assertFalse(section
                        .citation()
                        .blockIds()
                        .isEmpty());
            }
        }
    }

    @Test
    @DisplayName("includeSourcePointer true면 Facade 절 조회 결과와 같은 sourcePointer")
    void keepsSourcePointerWhenAsked() {

        try (SearchFixtures search = SearchFixtures
                .over(cacheRoot)) {
            Map<String, Object> arguments = arguments(
                    "big",
                    Budget.MAX,
                    null
            );
            arguments
                    .put(
                            "includeSourcePointer",
                            true
                    );
            List<SectionResult> sections = sections(success(call(
                    tool(search),
                    arguments
            )));

            assertEquals(
                    search
                            .searchFacade()
                            .section(new SectionRequest(
                                    TestPacks.PROJECT,
                                    TestPacks.VERSION,
                                    null,
                                    SectionPacks
                                            .sectionId("big"),
                                    null
                            ))
                            .sections(),
                    sections
            );
            assertEquals(
                    "block-big-0",
                    sections
                            .getFirst()
                            .citation()
                            .sourcePointer()
                            .getFirst()
                            .blockId()
            );
        }
    }

    @Test
    @DisplayName("boolean 아닌 includeSourcePointer의 INVALID_INPUT")
    void rejectsNonBooleanFlag() {

        try (SearchFixtures search = SearchFixtures
                .over(cacheRoot)) {
            GetDocumentSectionTool tool = tool(search);

            for (Object flag : new Object[] {"true", 1, "false"}) {
                Map<String, Object> arguments = arguments(
                        "big",
                        Budget.DEFAULT,
                        null
                );
                arguments
                        .put(
                                "includeSourcePointer",
                                flag
                        );
                CallToolResult result = call(
                        tool,
                        arguments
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
    @DisplayName("includeProvenance 없으면 모든 절의 출처 상세 필드가 빠진 인용과 청크 JSON")
    void omitsProvenanceByDefault() {

        try (SearchFixtures search = SearchFixtures
                .over(cacheRoot)) {
            JsonNode results = JSON
                    .valueToTree(success(call(
                            tool(search),
                            compactArguments(Budget.MAX)
                    )))
                    .get("results");

            assertEquals(
                    4,
                    results
                            .size()
            );

            for (JsonNode section : results) {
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
                        names(section
                                .get("citation"))
                );
                assertEquals(
                        Set
                                .of(
                                        "documentId",
                                        "sectionId",
                                        "parentSectionId",
                                        "ordinal"
                                ),
                        names(section
                                .get("attributes"))
                );

                for (JsonNode chunk : section
                        .get("chunks")) {
                    assertEquals(
                            Set
                                    .of("text"),
                            names(chunk)
                    );
                }
            }
        }
    }

    @Test
    @DisplayName("출처 상세를 빼도 빠진 첫 절의 nextFromOrdinal")
    void continuesCompactSections() {

        try (SearchFixtures search = SearchFixtures
                .over(cacheRoot)) {
            ToolSuccess partial = success(call(
                    tool(search),
                    compactArguments(PARTIAL_BUDGET)
            ));
            int kept = partial
                    .results()
                    .size();

            assertTrue(partial
                    .truncated());
            assertTrue(kept > 0 && kept < 4);
            assertEquals(
                    kept,
                    partial
                            .nextFromOrdinal()
            );
        }
    }

    @Test
    @DisplayName("boolean 아닌 includeProvenance의 INVALID_INPUT")
    void rejectsNonBooleanProvenance() {

        try (SearchFixtures search = SearchFixtures
                .over(cacheRoot)) {
            GetDocumentSectionTool tool = tool(search);

            for (Object flag : new Object[] {"true", 1, "false"}) {
                Map<String, Object> arguments = arguments(
                        "big",
                        Budget.DEFAULT,
                        null
                );
                arguments
                        .put(
                                "includeProvenance",
                                flag
                        );
                CallToolResult result = call(
                        tool,
                        arguments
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
    @DisplayName("읽기 전용 Tool 정의와 필수 인자")
    void declaresReadOnlyTool() {

        try (SearchFixtures search = SearchFixtures
                .over(cacheRoot)) {
            GetDocumentSectionTool tool = tool(search);

            assertEquals(
                    "get_document_section",
                    tool
                            .specification()
                            .tool()
                            .name()
            );
            assertTrue(tool
                    .specification()
                    .tool()
                    .annotations()
                    .readOnlyHint());
            assertEquals(
                    List
                            .of(
                                    "project",
                                    "exactVersion",
                                    "sectionId"
                            ),
                    tool
                            .specification()
                            .tool()
                            .inputSchema()
                            .get("required")
            );
        }
    }

    // 시험 검색 계층 위의 Tool
    private GetDocumentSectionTool tool(SearchFixtures search) {

        return new GetDocumentSectionTool(
                search
                        .searchFacade(),
                toolResponses
        );
    }

    // Tool 호출 결과
    private static CallToolResult call(
            GetDocumentSectionTool tool,
            Map<String, Object> arguments
    ) {

        return tool
                .specification()
                .callHandler()
                .apply(
                        null,
                        CallToolRequest
                                .builder(GetDocumentSectionTool.NAME)
                                .arguments(arguments)
                                .build()
                );
    }

    // 기본 프로젝트와 버전, 키 절, 예산, 이어 읽기 위치, 출처 상세를 켠 인자
    private static Map<String, Object> arguments(
            String key,
            int maxContextTokens,
            Integer fromOrdinal
    ) {

        Map<String, Object> arguments = new HashMap<>();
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
                        "sectionId",
                        SectionPacks
                                .sectionId(key)
                );
        arguments
                .put(
                        "maxContextTokens",
                        maxContextTokens
                );
        arguments
                .put(
                        "includeProvenance",
                        true
                );

        if (fromOrdinal != null) {
            arguments
                    .put(
                            "fromOrdinal",
                            fromOrdinal
                    );
        }

        return arguments;
    }

    // big 절과 예산, includeProvenance 없는 인자
    private static Map<String, Object> compactArguments(int maxContextTokens) {

        Map<String, Object> arguments = arguments(
                "big",
                maxContextTokens,
                null
        );
        arguments
                .remove("includeProvenance");

        return arguments;
    }

    // 성공 응답 확인과 본문
    private static ToolSuccess success(CallToolResult result) {

        assertFalse(result
                .isError());

        return (ToolSuccess) result
                .structuredContent();
    }

    // 성공 응답의 절 목록
    private static List<SectionResult> sections(ToolSuccess success) {

        return success
                .results()
                .stream()
                .map(SectionResult.class::cast)
                .toList();
    }

    // JSON 객체의 필드 이름 집합
    private static Set<String> names(JsonNode node) {

        return Set
                .copyOf(node
                        .propertyNames());
    }
}
