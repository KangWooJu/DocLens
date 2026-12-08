package io.github.kangwooju.doclens.mcp.search.dto;

/** Pack 하나의 검색 방식 결정, retrieval은 BM25 요청이면 null, vectorQuery는 BM25로 답하면 null */
public record SearchPlan(
        Retrieval retrieval,
        VectorQuery vectorQuery
) {
}
