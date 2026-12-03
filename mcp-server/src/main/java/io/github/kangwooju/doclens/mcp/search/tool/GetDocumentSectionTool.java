package io.github.kangwooju.doclens.mcp.search.tool;

import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.stereotype.Component;

import io.github.kangwooju.doclens.mcp.global.input.ToolArguments;
import io.github.kangwooju.doclens.mcp.global.input.ToolDefinitions;
import io.github.kangwooju.doclens.mcp.global.mcp.McpToolEndpoint;
import io.github.kangwooju.doclens.mcp.global.response.ToolResponses;
import io.github.kangwooju.doclens.mcp.search.dto.SectionPage;
import io.github.kangwooju.doclens.mcp.search.dto.SectionRequest;
import io.github.kangwooju.doclens.mcp.search.dto.SectionResult;
import io.github.kangwooju.doclens.mcp.search.facade.SearchFacade;
import io.modelcontextprotocol.server.McpServerFeatures.SyncToolSpecification;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.Tool;
import lombok.RequiredArgsConstructor;

/**
 * get_document_section Tool, 설치 Pack 하나에서 절과 그 하위 절 전체 조회
 * 예산을 넘으면 절 단위로 뒤에서 빼고 nextFromOrdinal로 이어 읽기
 */
@Component
@RequiredArgsConstructor
public class GetDocumentSectionTool implements McpToolEndpoint {

    /** Tool 이름 */
    public static final String NAME = "get_document_section";

    private static final String PROJECT = "project";
    private static final String EXACT_VERSION = "exactVersion";
    private static final String BUILD_ID = "buildId";
    private static final String SECTION_ID = "sectionId";
    private static final String FROM_ORDINAL = "fromOrdinal";
    private static final int MAX_PROJECT_LENGTH = 128;
    private static final int MAX_VERSION_LENGTH = 64;
    private static final int MAX_BUILD_ID_LENGTH = 64;
    private static final int MAX_SECTION_ID_LENGTH = 128;

    private static final Set<String> ARGUMENTS = Set
            .of(
                    ToolArguments.MAX_CONTEXT_TOKENS,
                    ToolArguments.INCLUDE_SOURCE_POINTER,
                    ToolArguments.INCLUDE_PROVENANCE,
                    PROJECT,
                    EXACT_VERSION,
                    BUILD_ID,
                    SECTION_ID,
                    FROM_ORDINAL
            );

    private final SearchFacade searchFacade;

    private final ToolResponses toolResponses;

    /** get_document_section Tool 등록 정보 */
    @Override
    public SyncToolSpecification specification() {

        return SyncToolSpecification
                .builder()
                .tool(definition())
                .callHandler((exchange, request) -> toolResponses
                        .guard(
                                NAME,
                                () -> call(request
                                        .arguments())
                        ))
                .build();
    }

    // 인자 검사 뒤 절 트리 조회와 절 단위 예산 확인 응답
    private CallToolResult call(Map<String, Object> arguments) {

        Map<String, Object> safeArguments = ToolArguments
                .requireOnly(
                        arguments,
                        ARGUMENTS
                );
        int budget = ToolArguments
                .maxContextTokens(safeArguments);
        boolean includeSourcePointer = ToolArguments
                .includeSourcePointer(safeArguments);
        boolean includeProvenance = ToolArguments
                .includeProvenance(safeArguments);
        SectionPage page = searchFacade
                .section(request(safeArguments));
        List<SectionResult> sections = includeSourcePointer
                ? page
                        .sections()
                : page
                        .sections()
                        .stream()
                        .map(SectionResult::withoutSourcePointer)
                        .toList();
        List<?> shown = includeProvenance
                ? sections
                : sections
                        .stream()
                        .map(SectionResult::withoutProvenance)
                        .toList();

        return toolResponses
                .continuable(
                        page
                                .readiness(),
                        page
                                .resolved(),
                        shown,
                        budget,
                        kept -> kept < sections
                                .size()
                                ? sections
                                        .get(kept)
                                        .attributes()
                                        .ordinal()
                                : null
                );
    }

    // 검사한 인자의 절 조회 요청 변환
    private static SectionRequest request(Map<String, Object> arguments) {

        return new SectionRequest(
                ToolArguments
                        .text(
                                arguments,
                                PROJECT,
                                MAX_PROJECT_LENGTH
                        ),
                ToolArguments
                        .text(
                                arguments,
                                EXACT_VERSION,
                                MAX_VERSION_LENGTH
                        ),
                ToolArguments
                        .optionalText(
                                arguments,
                                BUILD_ID,
                                MAX_BUILD_ID_LENGTH
                        ),
                ToolArguments
                        .text(
                                arguments,
                                SECTION_ID,
                                MAX_SECTION_ID_LENGTH
                        ),
                arguments
                        .get(FROM_ORDINAL) == null
                        ? null
                        : ToolArguments
                                .integer(
                                        arguments,
                                        FROM_ORDINAL,
                                        0,
                                        Integer.MAX_VALUE,
                                        0
                                )
        );
    }

    // Tool 정의(이름, 설명, 입력 schema)
    private static Tool definition() {

        return ToolDefinitions
                .readOnly(
                        NAME,
                        "Get a document section",
                        "Returns one section and all of its subsections from one installed Pack, in document order. "
                                + "Code tabs show the default variant only. "
                                + "For a leaf search result, pass its parentSectionId to read the surrounding section. "
                                + "When the budget is too small, whole sections are dropped from the end "
                                + "and nextFromOrdinal tells where to continue with fromOrdinal. "
                                + "citation.sourcePointer is empty unless includeSourcePointer is true. "
                                + "Unless includeProvenance is true, results omit citation sourceUrl, originalUrl, finalUrl, "
                                + "packId, buildId, checksum and blockIds and each chunk's chunkId; "
                                + "resolved carries the Pack's buildId.",
                        Map
                                .of(
                                        ToolArguments.MAX_CONTEXT_TOKENS,
                                        ToolDefinitions
                                                .budgetProperty(),
                                        ToolArguments.INCLUDE_SOURCE_POINTER,
                                        ToolDefinitions
                                                .sourcePointerProperty(),
                                        ToolArguments.INCLUDE_PROVENANCE,
                                        ToolDefinitions
                                                .provenanceProperty(),
                                        PROJECT,
                                        ToolDefinitions
                                                .textProperty(MAX_PROJECT_LENGTH),
                                        EXACT_VERSION,
                                        ToolDefinitions
                                                .textProperty(MAX_VERSION_LENGTH),
                                        BUILD_ID,
                                        ToolDefinitions
                                                .textProperty(MAX_BUILD_ID_LENGTH),
                                        SECTION_ID,
                                        ToolDefinitions
                                                .textProperty(MAX_SECTION_ID_LENGTH),
                                        FROM_ORDINAL,
                                        Map
                                                .of(
                                                        "type",
                                                        "integer",
                                                        "minimum",
                                                        0
                                                )
                                ),
                        List
                                .of(
                                        PROJECT,
                                        EXACT_VERSION,
                                        SECTION_ID
                                )
                );
    }
}
