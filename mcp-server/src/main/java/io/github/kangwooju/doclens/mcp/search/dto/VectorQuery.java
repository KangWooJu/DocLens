package io.github.kangwooju.doclens.mcp.search.dto;

import io.github.kangwooju.doclens.mcp.search.type.SearchMode;

/** 벡터를 쓰는 검색의 방식과 질의 벡터, mode는 VECTOR 또는 HYBRID */
public record VectorQuery(
        SearchMode mode,
        float[] vector
) {
}
