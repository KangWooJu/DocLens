package io.github.kangwooju.doclens.mcp.global.response.dto;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonInclude;

import io.github.kangwooju.doclens.mcp.global.response.type.Readiness;

/** Tool 성공 응답, nextCursor는 아직 항상 null, nextFromOrdinal은 이어 읽을 위치가 있을 때만, retrieval은 검색 방식을 알릴 때만 출력 */
public record ToolSuccess(
        int schemaVersion,
        String status,
        Readiness readiness,
        Object resolved,
        List<?> results,
        boolean truncated,
        String nextCursor,
        @JsonInclude(JsonInclude.Include.NON_NULL) Integer nextFromOrdinal,
        List<?> omissions,
        Budget budget,
        boolean externalData,
        @JsonInclude(JsonInclude.Include.NON_NULL) Object retrieval
) {

    /** 목록 불변 사본 */
    public ToolSuccess {

        results = List
                .copyOf(results);
        omissions = List
                .copyOf(omissions);
    }

    /** 누락 없는 성공 응답 초안, nextFromOrdinal은 이어 읽기가 없으면 null, retrieval은 알리지 않으면 null */
    public static ToolSuccess of(
            Readiness readiness,
            Object resolved,
            List<?> results,
            int requestedBudget,
            boolean truncated,
            Integer nextFromOrdinal,
            Object retrieval
    ) {

        return new ToolSuccess(
                1,
                "OK",
                readiness,
                resolved,
                results,
                truncated,
                null,
                nextFromOrdinal,
                List
                        .of(),
                Budget
                        .initial(requestedBudget),
                true,
                retrieval
        );
    }

    /** 예산 값만 바꾼 사본 */
    public ToolSuccess withBudget(Budget newBudget) {

        return new ToolSuccess(
                schemaVersion,
                status,
                readiness,
                resolved,
                results,
                truncated,
                nextCursor,
                nextFromOrdinal,
                omissions,
                newBudget,
                externalData,
                retrieval
        );
    }
}
