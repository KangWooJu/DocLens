package io.github.kangwooju.doclens.mcp.global.response;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import io.github.kangwooju.doclens.mcp.global.response.dto.Budget;
import io.github.kangwooju.doclens.mcp.global.response.dto.ToolError;
import io.github.kangwooju.doclens.mcp.global.response.dto.ToolSuccess;
import io.github.kangwooju.doclens.mcp.global.response.exception.InvalidToolInputException;
import io.github.kangwooju.doclens.mcp.global.response.exception.ToolFailureException;
import io.github.kangwooju.doclens.mcp.global.response.type.Readiness;
import io.github.kangwooju.doclens.mcp.global.response.type.ToolErrorCode;
import io.modelcontextprotocol.json.McpJsonMapper;
import io.modelcontextprotocol.json.jackson3.JacksonMcpJsonMapper;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.TextContent;
import tools.jackson.databind.json.JsonMapper;

@DisplayName("Tool 응답 조립")
class ToolResponsesTests {

    private final McpJsonMapper jsonMapper = new JacksonMcpJsonMapper(JsonMapper
            .builder()
            .build());

    private final ToolResponses toolResponses = new ToolResponses(jsonMapper);

    @Test
    @DisplayName("응답 줄 전체 바이트와 일치하는 예산 보고")
    void reportsWireBytesOfWholeResponse() {

        CallToolResult result = toolResponses
                .success(
                        Readiness.NOT_READY,
                        null,
                        List
                                .of(Map
                                        .of(
                                                "kind",
                                                "STATUS"
                                        )),
                        Budget.DEFAULT,
                        false
                );
        ToolSuccess success = (ToolSuccess) result
                .structuredContent();

        assertFalse(result
                .isError());
        assertEquals(
                toolResponses
                        .wireBytes(
                                result,
                                ToolResponses.RESERVED_ID
                        ),
                success
                        .budget()
                        .wireBytes()
        );
        assertEquals(
                (success
                        .budget()
                        .wireBytes() + 2) / 3,
                success
                        .budget()
                        .estimatedTokens()
        );
        assertEquals(
                ToolResponses.CONTENT_TEXT,
                jsonMapper
                        .convertValue(
                                result
                                        .content()
                                        .getFirst(),
                                Map.class
                        )
                        .get("text")
        );
    }

    @Test
    @DisplayName("실제 id 기준 예산 재계산: 짧은 정수 id의 정확한 wireBytes, 긴 문자열 id의 예산 초과 처리")
    void finalizesBudgetForRealRequestId() {

        CallToolResult reserved = toolResponses
                .success(
                        Readiness.NOT_READY,
                        null,
                        List
                                .of(Map
                                        .of(
                                                "kind",
                                                "STATUS"
                                        )),
                        Budget.MIN,
                        false
                );
        CallToolResult forSmallId = toolResponses
                .finalizeFor(
                        reserved,
                        7
                );
        ToolSuccess exact = (ToolSuccess) forSmallId
                .structuredContent();

        assertFalse(forSmallId
                .isError());
        assertEquals(
                toolResponses
                        .wireBytes(
                                forSmallId,
                                7
                        ),
                exact
                        .budget()
                        .wireBytes()
        );
        assertTrue(exact
                .budget()
                .wireBytes() < ((ToolSuccess) reserved
                        .structuredContent())
                        .budget()
                        .wireBytes());

        String exoticId = "x"
                .repeat(2000);
        CallToolResult forExoticId = toolResponses
                .finalizeFor(
                        reserved,
                        exoticId
                );

        assertTrue(forExoticId
                .isError());
        assertEquals(
                ToolErrorCode.BUDGET_TOO_SMALL,
                ((ToolError) forExoticId
                        .structuredContent())
                        .code()
        );

        CallToolResult error = toolResponses
                .error(ToolError
                        .of(ToolErrorCode.NOT_READY));

        assertEquals(
                error,
                toolResponses
                        .finalizeFor(
                                error,
                                exoticId
                        )
        );
    }

    @Test
    @DisplayName("오류 응답 content의 오류 코드와 최소 예산, 성공 응답 content의 고정 문구")
    void putsErrorReasonInContentText() {

        assertEquals(
                "{\"schemaVersion\":1,\"status\":\"ERROR\",\"code\":\"NOT_READY\"}",
                contentText(toolResponses
                        .error(ToolError
                                .of(ToolErrorCode.NOT_READY)))
        );
        assertTrue(contentText(toolResponses
                .error(ToolError
                        .budgetTooSmall(5120)))
                .contains("\"minBudget\":5120"));
        assertEquals(
                ToolResponses.CONTENT_TEXT,
                contentText(toolResponses
                        .success(
                                Readiness.READY,
                                null,
                                List
                                        .of(),
                                Budget.DEFAULT,
                                false
                        ))
        );
    }

    @Test
    @DisplayName("첫 결과도 넘치는 응답의 BUDGET_TOO_SMALL과 최소 예산")
    void rejectsOversizedResultWithMinimumBudget() {

        List<Map<String, String>> results = List
                .of(Map
                        .of(
                                "text",
                                "x"
                                        .repeat(1200)
                        ));

        CallToolResult tooSmall = toolResponses
                .success(
                        Readiness.READY,
                        null,
                        results,
                        Budget.MIN,
                        false
                );
        ToolError error = (ToolError) tooSmall
                .structuredContent();

        assertTrue(tooSmall
                .isError());
        assertEquals(
                ToolErrorCode.BUDGET_TOO_SMALL,
                error
                        .code()
        );
        assertFalse(error
                .unservableAtHardCap());

        CallToolResult fits = toolResponses
                .success(
                        Readiness.READY,
                        null,
                        results,
                        Math
                                .toIntExact(error
                                        .minBudget()),
                        false
                );
        CallToolResult justBelow = toolResponses
                .success(
                        Readiness.READY,
                        null,
                        results,
                        Math
                                .toIntExact(error
                                        .minBudget() - 1),
                        false
                );

        assertFalse(fits
                .isError());
        assertTrue(justBelow
                .isError());
    }

    @Test
    @DisplayName("덧붙일 결과는 남은 예산에 드는 것만 추가, 앞쪽 결과 유지, 빠진 것이 있으면 truncated")
    void fillsLeftoverBudgetWithExtras() {

        Map<String, String> big = text(
                "x",
                400
        );
        Map<String, String> small = text(
                "y",
                30
        );
        ToolSuccess filled = withExtras(
                List
                        .of(
                                big,
                                big,
                                big
                        ),
                List
                        .of(
                                big,
                                small
                        )
        );

        assertEquals(
                List
                        .of(
                                big,
                                big,
                                small
                        ),
                filled
                        .results()
        );
        assertTrue(filled
                .truncated());
        assertTrue(filled
                .budget()
                .fitsRequested());

        ToolSuccess whole = withExtras(
                List
                        .of(big),
                List
                        .of(small)
        );

        assertEquals(
                2,
                whole
                        .results()
                        .size()
        );
        assertFalse(whole
                .truncated());

        ToolSuccess full = withExtras(
                List
                        .of(
                                big,
                                big
                        ),
                List
                        .of(big)
        );

        assertEquals(
                2,
                full
                        .results()
                        .size()
        );
        assertTrue(full
                .truncated());
    }

    @Test
    @DisplayName("덧붙인 결과가 있어도 UUID 길이의 문자열 id에서 응답 유지")
    void keepsExtrasForStringId() {

        Map<String, String> first = text(
                "x",
                400
        );

        // 남는 자리가 다른 여러 길이로 경계 확인
        for (int length = 600; length < 760; length++) {
            CallToolResult result = toolResponses
                    .success(
                            Readiness.READY,
                            null,
                            List
                                    .of(first),
                            List
                                    .of(text(
                                            "y",
                                            length
                                    )),
                            500,
                            null
                    );

            assertFalse(toolResponses
                    .finalizeFor(
                            result,
                            "123e4567-e89b-42d3-a456-426614174000"
                    )
                    .isError());
        }
    }

    // 예산 500의 덧붙임 응답
    private ToolSuccess withExtras(
            List<Map<String, String>> results,
            List<Map<String, String>> extras
    ) {

        return (ToolSuccess) toolResponses
                .success(
                        Readiness.READY,
                        null,
                        results,
                        extras,
                        500,
                        null
                )
                .structuredContent();
    }

    // 글자 하나를 length번 반복한 결과
    private static Map<String, String> text(
            String letter,
            int length
    ) {

        return Map
                .of(
                        "text",
                        letter
                                .repeat(length)
                );
    }

    @Test
    @DisplayName("예산을 넘는 뒤쪽 결과 제외와 truncated 표시, 빈 결과의 성공")
    void dropsTrailingResultsOverBudget() {

        List<Map<String, String>> results = Collections
                .nCopies(
                        3,
                        Map
                                .of(
                                        "text",
                                        "x"
                                                .repeat(400)
                                )
                );

        CallToolResult trimmed = toolResponses
                .success(
                        Readiness.READY,
                        null,
                        results,
                        500,
                        false
                );
        ToolSuccess success = (ToolSuccess) trimmed
                .structuredContent();

        assertFalse(trimmed
                .isError());
        assertEquals(
                2,
                success
                        .results()
                        .size()
        );
        assertTrue(success
                .truncated());
        assertTrue(success
                .budget()
                .fitsRequested());

        CallToolResult empty = toolResponses
                .success(
                        Readiness.NOT_READY,
                        null,
                        List
                                .of(),
                        Budget.MIN,
                        false
                );

        assertFalse(empty
                .isError());
        assertFalse(((ToolSuccess) empty
                .structuredContent())
                .truncated());
    }

    @Test
    @DisplayName("크기가 다른 절 400개에서 예산마다 선형 탐색과 같은 응답")
    void matchesLinearScan() {

        List<Map<String, Object>> sections = IntStream
                .range(
                        0,
                        400
                )
                .mapToObj(ordinal -> Map
                        .<String, Object>of(
                                "ordinal",
                                ordinal,
                                "text",
                                "절"
                                        .repeat(1 + ordinal * 37 % 211)
                        ))
                .toList();

        for (int size : new int[] {1, 2, 3, 58, 400}) {
            List<Map<String, Object>> results = sections
                    .subList(
                            0,
                            size
                    );
            int whole = wholeBudget(results);

            for (int budget : new int[] {Budget.MIN, 300, 512, 1000, 4096, 9999, Budget.MAX, whole - 1, whole}) {
                if (budget < Budget.MIN || budget > Budget.MAX) {
                    continue;
                }

                assertEquals(
                        linearScan(
                                results,
                                budget
                        ),
                        continuable(
                                results,
                                budget
                        ),
                        size + " sections, budget " + budget
                );
            }
        }
    }

    @Test
    @DisplayName("첫 절이 가장 크거나 마지막 절이 아주 작을 때도 선형 탐색과 같은 응답, 첫 절이 안 들어가면 같은 최소 예산")
    void matchesLinearScanOnUnevenSections() {

        Map<String, Object> large = Map
                .of(
                        "text",
                        "x"
                                .repeat(1200)
                );
        Map<String, Object> tiny = Map
                .of();

        for (List<Map<String, Object>> results : List
                .of(
                        List
                                .of(
                                        large,
                                        tiny
                                ),
                        Stream
                                .concat(
                                        Stream
                                                .of(large),
                                        Collections
                                                .nCopies(
                                                        19,
                                                        tiny
                                                )
                                                .stream()
                                )
                                .toList()
                )) {
            int rejected = 0;

            for (int budget = Budget.MIN; budget <= 800; budget++) {
                CallToolResult expected = linearScan(
                        results,
                        budget
                );

                if (expected
                        .isError()) {
                    rejected++;
                }

                assertEquals(
                        expected,
                        continuable(
                                results,
                                budget
                        ),
                        results
                                .size() + " sections, budget " + budget
                );
            }

            assertTrue(rejected > 0);
            assertFalse(continuable(
                    results,
                    800
            )
                    .isError());
        }
    }

    @Test
    @DisplayName("전체가 딱 들어가는 예산의 완전한 응답, 1토큰 모자란 예산의 잘림 표시와 이어 읽을 위치")
    void cutsOnlyBelowWholeBudget() {

        List<Map<String, Object>> results = IntStream
                .range(
                        0,
                        80
                )
                .mapToObj(ordinal -> Map
                        .<String, Object>of(
                                "ordinal",
                                ordinal,
                                "text",
                                "x"
                                        .repeat(300)
                        ))
                .toList();
        int whole = wholeBudget(results);
        ToolSuccess complete = (ToolSuccess) continuable(
                results,
                whole
        )
                .structuredContent();
        ToolSuccess cut = (ToolSuccess) continuable(
                results,
                whole - 1
        )
                .structuredContent();

        assertEquals(
                80,
                complete
                        .results()
                        .size()
        );
        assertFalse(complete
                .truncated());
        assertNull(complete
                .nextFromOrdinal());
        assertEquals(
                79,
                cut
                        .results()
                        .size()
        );
        assertTrue(cut
                .truncated());
        assertEquals(
                79,
                cut
                        .nextFromOrdinal()
        );
    }

    @Test
    @DisplayName("예산 필드 없는 일반 오류 직렬화")
    void omitsBudgetFieldsOnPlainError() throws Exception {

        String json = jsonMapper
                .writeValueAsString(ToolError
                        .of(ToolErrorCode.INVALID_INPUT));

        assertEquals(
                "{\"schemaVersion\":1,\"status\":\"ERROR\",\"code\":\"INVALID_INPUT\"}",
                json
        );
    }

    @Test
    @DisplayName("입력 위반의 INVALID_INPUT, 처리 실패의 해당 코드, 그 밖 예외의 INTERNAL_ERROR 변환")
    void guardsToolCalls() {

        CallToolResult invalid = toolResponses
                .guard(
                        "test",
                        () -> {
                            throw new InvalidToolInputException("bad");
                        }
                );
        CallToolResult notFound = toolResponses
                .guard(
                        "test",
                        () -> {
                            throw new ToolFailureException(ToolErrorCode.NOT_FOUND);
                        }
                );
        CallToolResult internal = toolResponses
                .guard(
                        "test",
                        () -> {
                            throw new IllegalStateException("secret query text");
                        }
                );

        assertEquals(
                ToolErrorCode.INVALID_INPUT,
                ((ToolError) invalid
                        .structuredContent())
                        .code()
        );
        assertEquals(
                ToolErrorCode.NOT_FOUND,
                ((ToolError) notFound
                        .structuredContent())
                        .code()
        );
        assertEquals(
                ToolErrorCode.INTERNAL_ERROR,
                ((ToolError) internal
                        .structuredContent())
                        .code()
        );
    }

    // 이어 읽을 위치를 결과 순번으로 알리는 실제 응답
    private CallToolResult continuable(
            List<Map<String, Object>> results,
            int budget
    ) {

        return toolResponses
                .continuable(
                        Readiness.READY,
                        null,
                        results,
                        budget,
                        count -> count < results
                                .size() ? count : null
                );
    }

    // 전체 결과가 들어가는 가장 작은 예산, 최대 예산보다 크면 최대 예산 + 1
    private int wholeBudget(List<Map<String, Object>> results) {

        CallToolResult whole = kept(
                results,
                results
                        .size(),
                Budget.MIN
        );

        if (!whole
                .isError()) {
            return Budget.MIN;
        }

        return (int) Math
                .min(
                        ((ToolError) whole
                                .structuredContent())
                                .minBudget(),
                        Budget.MAX + 1
                );
    }

    // 비교 기준: 뒤에서 하나씩 빼며 처음 들어가는 응답
    private CallToolResult linearScan(
            List<Map<String, Object>> results,
            int budget
    ) {

        CallToolResult result = null;

        for (int count = results
                .size(); count > 0; count--) {
            result = kept(
                    results,
                    count,
                    budget
            );

            if (!result
                    .isError()) {
                return result;
            }
        }

        return result;
    }

    // 앞쪽 count개만 담은 응답, 넘치면 BUDGET_TOO_SMALL
    private CallToolResult kept(
            List<Map<String, Object>> results,
            int count,
            int budget
    ) {

        boolean cut = count < results
                .size();
        ToolSuccess draft = ToolSuccess
                .of(
                        Readiness.READY,
                        null,
                        results
                                .subList(
                                        0,
                                        count
                                ),
                        budget,
                        cut,
                        cut ? count : null,
                        null
                );

        return toolResponses
                .finalizeFor(
                        CallToolResult
                                .builder()
                                .structuredContent(draft)
                                .build(),
                        ToolResponses.RESERVED_ID
                );
    }

    // 첫 content 항목의 글
    private static String contentText(CallToolResult result) {

        return ((TextContent) result
                .content()
                .getFirst())
                .text();
    }
}
