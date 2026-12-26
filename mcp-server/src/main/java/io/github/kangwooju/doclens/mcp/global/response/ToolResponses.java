package io.github.kangwooju.doclens.mcp.global.response;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.function.IntFunction;
import java.util.function.Supplier;

import org.springframework.stereotype.Component;

import io.github.kangwooju.doclens.mcp.global.input.ToolArguments;
import io.github.kangwooju.doclens.mcp.global.response.dto.Budget;
import io.github.kangwooju.doclens.mcp.global.response.dto.ToolError;
import io.github.kangwooju.doclens.mcp.global.response.dto.ToolSuccess;
import io.github.kangwooju.doclens.mcp.global.response.exception.ToolFailureException;
import io.github.kangwooju.doclens.mcp.global.response.type.Readiness;
import io.github.kangwooju.doclens.mcp.global.response.type.ToolErrorCode;
import io.modelcontextprotocol.json.McpJsonMapper;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.JSONRPCResponse;
import io.modelcontextprotocol.spec.McpSchema.TextContent;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/** Tool 응답 조립과 예산 계산, 예산은 JSON-RPC 응답 한 줄 전체 크기 기준 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ToolResponses {

    /** 성공 응답의 content 고정 문구, 본문은 structuredContent 전용 */
    public static final String CONTENT_TEXT = "External source data.";

    /** 예산 계산용 임시 id, 가장 긴 정수(20바이트) */
    public static final Object RESERVED_ID = Long.MIN_VALUE;

    // 덧붙일 결과의 예산 계산용 임시 id, UUID 같은 긴 문자열 id로 다시 계산해도 넘치지 않게 둔 여유
    private static final Object EXTRAS_ID = "x"
            .repeat(64);

    private static final int MAX_SETTLE_ROUNDS = 8;

    private final McpJsonMapper jsonMapper;

    /** 예산 안에 들어가는 결과만 담은 성공 응답, 첫 결과도 넘치면 BUDGET_TOO_SMALL */
    public CallToolResult success(
            Readiness readiness,
            Object resolved,
            List<?> results,
            int requestedBudget,
            boolean truncated
    ) {

        return success(
                readiness,
                resolved,
                results,
                requestedBudget,
                truncated,
                count -> null,
                null
        );
    }

    /**
     * 검색 방식(null이면 빼고)을 함께 담은 성공 응답, 예산 계산은 retrieval까지 포함한 응답 전체 기준
     * extras는 results를 예산에 맞춘 뒤 남은 자리에 드는 것만 차례로 덧붙임, results를 밀어내지 않음
     */
    public CallToolResult success(
            Readiness readiness,
            Object resolved,
            List<?> results,
            List<?> extras,
            int requestedBudget,
            Object retrieval
    ) {

        CallToolResult fitted = success(
                readiness,
                resolved,
                results,
                requestedBudget,
                false,
                count -> null,
                retrieval
        );

        if (extras
                .isEmpty() || !(fitted
                        .structuredContent() instanceof ToolSuccess success)) {
            return fitted;
        }

        int total = results
                .size() + extras
                        .size();
        List<Object> shown = new ArrayList<>(success
                .results());
        ToolSuccess largest = null;

        for (Object extra : extras) {
            shown
                    .add(extra);

            ToolSuccess settled = settle(
                    ToolSuccess
                            .of(
                                    readiness,
                                    resolved,
                                    shown,
                                    requestedBudget,
                                    shown
                                            .size() < total,
                                    null,
                                    retrieval
                            ),
                    EXTRAS_ID
            );

            if (settled
                    .budget()
                    .fitsRequested()) {
                largest = settled;
            } else {
                shown
                        .removeLast();
            }
        }

        // 아무것도 못 붙였으면 빠진 결과가 있다는 표시만 필요
        return largest == null
                ? success(
                        readiness,
                        resolved,
                        success
                                .results(),
                        requestedBudget,
                        true,
                        count -> null,
                        retrieval
                )
                : toolResult(
                        largest,
                        false
                );
    }

    /**
     * 예산 안에 들어가는 앞쪽 결과와 이어 읽을 위치를 담은 성공 응답, 첫 결과도 넘치면 BUDGET_TOO_SMALL
     * nextFromOrdinal은 남긴 결과 수를 받아 빠진 첫 결과의 위치를, 모두 남으면 null을 돌려줌
     */
    public CallToolResult continuable(
            Readiness readiness,
            Object resolved,
            List<?> results,
            int requestedBudget,
            IntFunction<Integer> nextFromOrdinal
    ) {

        return success(
                readiness,
                resolved,
                results,
                requestedBudget,
                false,
                nextFromOrdinal,
                null
        );
    }

    /** 실제 JSON-RPC id 기준으로 예산을 다시 계산한 전송용 결과, 성공 응답이 아니면 그대로 */
    public CallToolResult finalizeFor(
            CallToolResult result,
            Object requestId
    ) {

        if (!(result
                .structuredContent() instanceof ToolSuccess success)) {
            return result;
        }

        return fitOrReject(
                success,
                requestId
        );
    }

    /** 오류 응답 */
    public CallToolResult error(ToolError error) {

        return toolResult(
                error,
                true
        );
    }

    /** Tool 호출 실행, 처리 실패는 그 오류 코드, 그 밖 예외는 INTERNAL_ERROR */
    public CallToolResult guard(
            String toolName,
            Supplier<CallToolResult> call
    ) {

        try {
            return call
                    .get();
        } catch (ToolFailureException exception) {
            return error(ToolError
                    .of(exception
                            .code()));
        } catch (RuntimeException exception) {
            log
                    .error(
                            "tool {} failed: {}",
                            toolName,
                            exception
                                    .getClass()
                                    .getName()
                    );

            return error(ToolError
                    .of(ToolErrorCode.INTERNAL_ERROR));
        }
    }

    /** 주어진 id의 JSON-RPC 응답 한 줄(LF 포함) UTF-8 바이트 */
    public long wireBytes(
            CallToolResult result,
            Object requestId
    ) {

        return json(JSONRPCResponse
                .result(
                        requestId,
                        result
                ))
                .getBytes(StandardCharsets.UTF_8).length + 1L;
    }

    // 예산에 드는 가장 많은 앞쪽 결과를 이분 탐색
    // 전체를 먼저 확인, 전체가 들면 nextFromOrdinal이 빠져 줄어드는 유일한 지점이 이분 탐색 밖에 남음
    private CallToolResult success(
            Readiness readiness,
            Object resolved,
            List<?> results,
            int requestedBudget,
            boolean truncated,
            IntFunction<Integer> nextFromOrdinal,
            Object retrieval
    ) {

        int total = results
                .size();
        IntFunction<ToolSuccess> draft = count -> ToolSuccess
                .of(
                        readiness,
                        resolved,
                        results
                                .subList(
                                        0,
                                        count
                                ),
                        requestedBudget,
                        truncated || count < total,
                        nextFromOrdinal
                                .apply(count),
                        retrieval
                );

        ToolSuccess largest = null;
        int low = 1;
        int high = total;
        int count = total;

        while (low <= high) {
            ToolSuccess settled = settle(
                    draft
                            .apply(count),
                    RESERVED_ID
            );

            if (settled
                    .budget()
                    .fitsRequested()) {
                largest = settled;
                low = count + 1;
            } else {
                high = count - 1;
            }

            count = (low + high) / 2;
        }

        if (largest != null) {
            return toolResult(
                    largest,
                    false
            );
        }

        return fitOrReject(
                draft
                        .apply(Math
                                .min(
                                        1,
                                        total
                                )),
                RESERVED_ID
        );
    }

    // 예산 안이면 확정 응답, 넘치면 최소 예산을 담은 BUDGET_TOO_SMALL
    private CallToolResult fitOrReject(
            ToolSuccess draft,
            Object requestId
    ) {

        ToolSuccess settled = settle(
                draft,
                requestId
        );

        if (settled
                .budget()
                .fitsRequested()) {
            return toolResult(
                    settled,
                    false
            );
        }

        return error(ToolError
                .budgetTooSmall(minimumBudget(
                        draft,
                        requestId
                )));
    }

    // 예산 숫자 자릿수가 안정될 때까지 재직렬화한 응답
    private ToolSuccess settle(
            ToolSuccess draft,
            Object requestId
    ) {

        ToolSuccess current = draft
                .withBudget(Budget
                        .initial(draft
                                .budget()
                                .requested()));

        for (int round = 0; round < MAX_SETTLE_ROUNDS; round++) {
            Budget measured = current
                    .budget()
                    .measured(wireBytes(
                            toolResult(
                                    current,
                                    false
                            ),
                            requestId
                    ));

            if (measured
                    .equals(current
                            .budget())) {
                return current;
            }

            current = current
                    .withBudget(measured);
        }

        throw new IllegalStateException("budget did not settle");
    }

    // 같은 응답이 들어가는 가장 작은 요청 예산
    private long minimumBudget(
            ToolSuccess draft,
            Object requestId
    ) {

        long candidate = Budget.MIN;

        while (candidate <= Budget.MAX) {
            ToolSuccess settled = settle(
                    draft
                            .withBudget(Budget
                                    .initial((int) candidate)),
                    requestId
            );
            Budget budget = settled
                    .budget();

            if (budget
                    .fitsRequested()) {
                return candidate;
            }

            candidate = Math
                    .max(
                            candidate + 1,
                            Math
                                    .max(
                                            budget
                                                    .estimatedTokens(),
                                            (budget
                                                    .wireBytes() + 3) / 4
                                    )
                    );
        }

        return candidate;
    }

    // structuredContent와 content로 구성한 Tool 결과
    // 오류면 content에 고정 문구 대신 오류 JSON, isError 응답의 structuredContent를 모델에 넘기지 않는 클라이언트 대응
    private CallToolResult toolResult(
            Object payload,
            boolean isError
    ) {

        return CallToolResult
                .builder()
                .content(List
                        .of(TextContent
                                .builder(isError
                                        ? json(payload)
                                        : CONTENT_TEXT)
                                .build()))
                .structuredContent(payload)
                .isError(isError)
                .build();
    }

    // JSON 한 줄 직렬화
    private String json(Object value) {

        try {
            return jsonMapper
                    .writeValueAsString(value);
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }
}
